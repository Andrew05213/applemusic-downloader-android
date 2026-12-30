package dev.amdl.wrapper;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import dev.amdl.mobile.BuildConfig;
import dev.amdl.mobile.CloudLibrary;
import dev.amdl.mobile.Membership;
import dev.amdl.mobile.Prompt;
import dev.amdl.mobile.SessionResult;
import dev.amdl.mobile.WrapperNative;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/** Real JNI, Wrapper consent, Java provider and AndroidKeyStore; no SDK, Activity or HTTP. */
@RunWith(AndroidJUnit4.class)
public final class ProviderTest {
    private static final long OWNER = 451;
    private static final int LOGIN = 1, RESTORE = 2, LOGOUT = 3;
    private static final int UNAVAILABLE = 0, AUTHORIZED = 1, SIGNED_OUT = 2, DENIED = 3, CANCELLED = 5;
    private static final String DEV = "offline-provider-dev", USER = "offline-provider-user";
    private static final byte[] STORE = "{\"data\":[{\"type\":\"storefronts\",\"id\":\"cn\"}]}"
            .getBytes(StandardCharsets.UTF_8);

    private Context isolated;
    private Path root;
    private KeyStore keys;
    private AccountProvider provider;
    private final AtomicInteger starts = new AtomicInteger(), checks = new AtomicInteger();
    private final CountDownLatch waiting = new CountDownLatch(1);
    private volatile AccountProvider.Answer late;
    private volatile AccountProvider.Membership entitlement;
    private volatile int storefrontStatus = 200;
    private volatile boolean deny, pause;

    @Before public void setup() throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("m3IsolatedProvider")));
        assertTrue(!BuildConfig.M3_FIXTURE && !BuildConfig.MUSIC_KIT_ENABLED
                && BuildConfig.TOKEN_SERVICE_URL.isEmpty());
        assertTrue(WrapperNative.INSTANCE.getReady());
        assertFalse(WrapperNative.INSTANCE.getProviderBound());
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Path home = app.getNoBackupFilesDir().toPath();
        // Wrapper scopes its key to the app UID, not the supplied directory. Never reuse a key.
        keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        assertFalse(keys.containsAlias(SessionVault.ALIAS));
        assertTrue(Files.notExists(home.resolve(SessionVault.NAME).resolve("grant")));
        assertTrue(Files.notExists(home.resolve(SessionVault.NAME).resolve("grant.tmp")));
        root = Files.createTempDirectory(home, "provider-test-");
        isolated = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getNoBackupFilesDir() { return root.toFile(); }
        };
        bind();
    }

    private void bind() {
        AccountProvider.Authorizer ui = new AccountProvider.Authorizer() {
            @Override public void start(String developer, AccountProvider.Answer answer) {
                starts.incrementAndGet();
                if (Looper.myLooper() != Looper.getMainLooper() || !DEV.equals(developer)) {
                    answer.failed();
                } else if (pause) {
                    late = answer;
                    waiting.countDown();
                } else if (deny) {
                    answer.denied();
                } else {
                    answer.authorized(USER);
                }
            }
            @Override public void stop(AccountProvider.Answer answer) {}
        };
        // Inject at the Verification boundary, but use Wrapper's real storefront parser.
        AccountProvider next = new AccountProvider(isolated, () -> DEV, ui,
                (dev, user) -> entitlement, (dev, user) -> {
                    checks.incrementAndGet();
                    if (!DEV.equals(dev) || !USER.equals(user)) return AccountProvider.Access.Failed;
                    return Storefront.classify(storefrontStatus, new ByteArrayInputStream(STORE));
                }, 15000);
        assertTrue(next.bind());
        provider = next;
    }

    @After public void teardown() throws Exception {
        if (root == null) return;
        if (provider != null) {
            assertTrue(provider.release());
            new SessionVault(isolated, root.toString()).clear();
        }
        Files.deleteIfExists(root.resolve(SessionVault.NAME));
        Files.delete(root);
    }

    private SessionResult execute(int action, boolean proceed) throws Exception {
        WrapperNative bridge = WrapperNative.INSTANCE;
        FutureTask<SessionResult> task = new FutureTask<>(() ->
                bridge.run(OWNER, action, root.toString(), (dev, user) -> {
                    assertTrue(DEV.equals(dev) && USER.equals(user));
                    return new CloudLibrary(dev, user, request -> {
                        throw new AssertionError("Unexpected library call");
                    });
                }));
        Thread worker = new Thread(task, "isolated-provider");
        worker.start();
        try {
            if (action == LOGIN) {
                long until = SystemClock.elapsedRealtime() + 10000;
                Prompt q;
                while ((q = bridge.pending(OWNER)) == null && !task.isDone()
                        && SystemClock.elapsedRealtime() < until) SystemClock.sleep(20);
                assertNotNull("Expected Wrapper account consent", q);
                assertEquals(1, q.getKind());
                assertTrue(q.getFields().isEmpty());
                assertEquals(2, q.getButtons().size());
                assertEquals(1, q.getButtons().get(0).getRole());
                assertEquals(3, q.getButtons().get(1).getRole());
                assertFalse(provider.release());
                long button = q.getButtons().get(proceed ? 0 : 1).getId();
                assertEquals(0, bridge.submit(OWNER, q, button, Collections.emptyMap()));
                if (proceed && pause) {
                    assertTrue(waiting.await(10, TimeUnit.SECONDS));
                    bridge.cancel(OWNER);
                }
            }
            return task.get(20, TimeUnit.SECONDS);
        } finally {
            if (!task.isDone()) bridge.cancel(OWNER);
            worker.join(2000);
        }
    }

    private void expect(int action, int status) throws Exception {
        SessionResult result = execute(action, true);
        assertEquals(status, result.getStatus());
        assertNull(result.getClient());
        assertEquals(Membership.Unknown, result.getMembership());
    }

    private void authorized(int action, Membership membership) throws Exception {
        SessionResult result = execute(action, true);
        assertEquals(AUTHORIZED, result.getStatus());
        assertNotNull(result.getClient());
        assertEquals(membership, result.getMembership());
    }

    @Test public void encryptedRestoreAfterRebindAndExplicitMembershipOnly() throws Exception {
        expect(RESTORE, SIGNED_OUT);
        authorized(LOGIN, Membership.Unknown);
        Path record = root.resolve(SessionVault.NAME).resolve("grant");
        assertTrue(keys.containsAlias(SessionVault.ALIAS));
        assertNull(keys.getKey(SessionVault.ALIAS, null).getEncoded());
        String sealed = new String(Files.readAllBytes(record), StandardCharsets.ISO_8859_1);
        assertFalse(sealed.contains(USER) || sealed.contains(DEV));
        assertTrue(provider.release());
        expect(RESTORE, UNAVAILABLE);
        bind();
        entitlement = AccountProvider.Membership.Active;
        authorized(RESTORE, Membership.Active);
        entitlement = AccountProvider.Membership.Inactive;
        authorized(RESTORE, Membership.Inactive);
        entitlement = null;
        authorized(RESTORE, Membership.Unknown);
        assertEquals(1, starts.get());
        assertEquals(4, checks.get());
        expect(LOGOUT, SIGNED_OUT);
        assertFalse(keys.containsAlias(SessionVault.ALIAS));
        assertTrue(Files.notExists(record));
        expect(RESTORE, SIGNED_OUT);
    }

    @Test public void cancellationBeforeAndDuringAuthorizationRejectsLateResult() throws Exception {
        assertEquals(CANCELLED, execute(LOGIN, false).getStatus());
        assertEquals(0, starts.get());
        pause = true;
        expect(LOGIN, CANCELLED);
        assertFalse(late.authorized(USER));
        assertEquals(0, checks.get());
        expect(RESTORE, SIGNED_OUT);
        assertFalse(keys.containsAlias(SessionVault.ALIAS));
    }

    @Test public void deniedGrantAndStorefrontFailureNeverCreateSession() throws Exception {
        deny = true;
        expect(LOGIN, DENIED);
        assertEquals(0, checks.get());
        deny = false;
        storefrontStatus = 403;
        expect(LOGIN, DENIED);
        storefrontStatus = 401;
        expect(LOGIN, UNAVAILABLE);
        assertEquals(2, checks.get());
        expect(RESTORE, SIGNED_OUT);
        assertFalse(keys.containsAlias(SessionVault.ALIAS));
    }
}
