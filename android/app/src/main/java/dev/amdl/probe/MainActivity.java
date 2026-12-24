package dev.amdl.probe;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public final class MainActivity extends Activity {
    private static native String probe(String file);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView view = new ScrollView(this);
        TextView text = new TextView(this);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        text.setPadding(pad, 3 * pad, pad, 2 * pad);
        text.setTextSize(19);
        text.setLineSpacing(8, 1.2f);
        text.setTextIsSelectable(true);
        view.addView(text);
        setContentView(view);

        String result;
        try {
            System.loadLibrary("m0");
            String info = probe(new File(getFilesDir(), "scratch").getPath());
            result = info == null ? "FAIL native-probe" : "PASS " + info;
        } catch (LinkageError e) {
            result = "FAIL " + e.getClass().getSimpleName();
        }
        result += " api=" + Build.VERSION.SDK_INT;
        try (FileOutputStream out = openFileOutput("result", MODE_PRIVATE)) {
            out.write(result.getBytes(StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            result = "FAIL report-write";
        }
        text.setText("AMDL   /   M0\n\n" + (result.startsWith("PASS") ?
            "基础环境检测通过" : "基础环境检测失败") + "\n\n" +
            result.replace(" ", "\n") +
            "\n\n检测范围：应用启动、JNI 加载、应用身份和私有文件读写。\n\n不含 Lite 引擎，不测试登录、播放或下载。");
    }
}
