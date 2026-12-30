package dev.amdl.mobile

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.delay

// Wrapper AuthInteraction v1. IDs are opaque; neither labels nor their order convey actions.
private const val CANCEL_ROLE = 3

private fun AuthField.labelText() = label.ifBlank {
    when (type) {
        2 -> "密码"
        3 -> "邮箱"
        4 -> "数字"
        5 -> "验证码"
        7 -> "Apple 账户"
        else -> "内容"
    }
}

private fun AuthField.keyboard() = when {
    type == 5 || (type == 2 && digits) -> KeyboardType.NumberPassword
    type == 2 -> KeyboardType.Password
    digits || type == 4 -> KeyboardType.Number
    type == 3 -> KeyboardType.Email
    else -> KeyboardType.Text
}

private fun validateFields(fields: List<AuthField>, input: Map<Long, String>): String? {
    var total = 0
    for (field in fields) {
        val value = input[field.id].orEmpty()
        if (value.isEmpty()) {
            if (field.required) return "请填写${field.labelText()}"
            continue
        }
        val bytes = value.toByteArray(Charsets.UTF_8)
        val length = bytes.size
        bytes.fill(0)
        if (length !in field.min..field.max || '\u0000' in value)
            return "${field.labelText()}的长度或格式不符合要求"
        if (field.digits && value.any { it !in '0'..'9' }) return "${field.labelText()}只能填写数字"
        total += length
    }
    return if (total > 16384) "输入内容过长" else null
}

@Composable
fun AccountDialog(prompt: Prompt, error: String?, submit: (Long, Map<Long, String>) -> Unit,
                  cancel: () -> Unit, timeout: () -> Unit) {
    key(prompt.attempt, prompt.request, prompt.deadline) {
        val answers = remember { mutableStateMapOf<Long, TextFieldValue>() }
        var invalid by remember { mutableStateOf<String?>(null) }
        var sent by remember { mutableStateOf(false) }
        var closed by remember { mutableStateOf(false) }
        val onCancel by rememberUpdatedState(cancel)
        val onTimeout by rememberUpdatedState(timeout)
        fun dismiss(expired: Boolean = false) {
            if (!closed) {
                closed = true
                answers.clear()
                if (expired) onTimeout() else onCancel()
            }
        }
        DisposableEffect(Unit) { onDispose { answers.clear() } }
        LaunchedEffect(error, sent) { if (error != null) sent = false }
        var remaining by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) {
            while (true) {
                val left = prompt.deadline - SystemClock.elapsedRealtime()
                if (left <= 0) {
                    if (!sent) dismiss(expired = true)
                    break
                }
                remaining = (left + 999) / 1000
                delay(minOf(1000L, left))
            }
        }
        val unsupported = prompt.kind !in 1..5 ||
            prompt.fields.any { it.type !in 1..5 && it.type != 7 } ||
            prompt.buttons.any { it.enabled && it.role !in 1..4 } ||
            prompt.buttons.none { it.enabled && it.role != CANCEL_ROLE }
        val fallback = when (prompt.kind) {
            1 -> "选择账户"
            2 -> "登录未完成"
            4 -> "登录 Apple Music"
            5 -> "输入验证码"
            else -> "Apple 账户验证"
        }
        if (!closed) Dialog(onDismissRequest = { dismiss() }, properties = DialogProperties(
            dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn
        )) {
            Surface(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Plain text only. A URL or suggested action is never an instruction.
                    Text(prompt.title.ifBlank { fallback }, style = MaterialTheme.typography.titleLarge)
                    if (!BuildConfig.M3_FIXTURE && prompt.kind == 1) {
                        Text("前往 Apple Music，授权此应用读取你的云端资料库？")
                    } else if (prompt.message.isNotBlank()) Text(prompt.message)
                    if (unsupported) {
                        Text("此验证方式暂不支持，本次登录将结束。")
                    } else if (!sent) {
                        prompt.fields.forEach { field ->
                            key(field.id) {
                                OutlinedTextField(
                                    value = answers[field.id] ?: TextFieldValue(),
                                    onValueChange = {
                                        if (it.text.length <= field.max && '\u0000' !in it.text &&
                                            (!field.digits || it.text.all { c -> c in '0'..'9' })) {
                                            answers[field.id] = it
                                            invalid = null
                                        }
                                    },
                                    label = { Text(field.labelText() + if (field.required) "（必填）" else "") },
                                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                                    keyboardOptions = KeyboardOptions(keyboardType = field.keyboard(), autoCorrectEnabled = false),
                                    visualTransformation = if (field.type == 2 || field.type == 5)
                                        PasswordVisualTransformation() else VisualTransformation.None
                                )
                            }
                        }
                    }
                    (invalid ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (sent) Text("正在验证…")
                    else Text("剩余 ${remaining} 秒", style = MaterialTheme.typography.bodySmall)
                    if (!unsupported && !sent) {
                        prompt.buttons.filter { it.role != CANCEL_ROLE }.forEach { button ->
                            Button(onClick = {
                                if (SystemClock.elapsedRealtime() >= prompt.deadline) {
                                    dismiss(expired = true)
                                } else if (!sent && !closed) {
                                    val values = answers.mapValues { it.value.text }.filterValues { it.isNotEmpty() }
                                    invalid = validateFields(prompt.fields, values)
                                    if (invalid == null) {
                                        sent = true
                                        answers.clear()
                                        submit(button.id, values)
                                    }
                                }
                            }, enabled = button.enabled && button.label.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                                Text(if (!BuildConfig.M3_FIXTURE && prompt.kind == 1) "继续" else button.label)
                            }
                        }
                    }
                    TextButton(onClick = { dismiss() }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (unsupported) "已了解" else "取消")
                    }
                }
            }
        }
    }
}
