package org.feeluown.mobile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun ProviderQrLoginPanel(
    provider: ProviderInfo,
    qrState: ProviderQrLoginUiState?,
    authBusy: Boolean,
    onStartQrLogin: (ProviderQrLoginChannel) -> Unit,
    onCancelQrLogin: () -> Unit,
) {
    var selectedChannel by remember(provider.providerId) {
        mutableStateOf(ProviderQrLoginChannel.WeChat)
    }

    LaunchedEffect(provider.providerId, selectedChannel) {
        onStartQrLogin(selectedChannel)
    }

    DisposableEffect(provider.providerId) {
        onDispose { onCancelQrLogin() }
    }

    val decodedBitmap = remember(qrState?.imageBytes) {
        qrState?.imageBytes?.let(::decodeQrImageBitmap)
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(FuoSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(FuoSpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val channels = listOf(
            ProviderQrLoginChannel.WeChat to "微信扫码",
            ProviderQrLoginChannel.QQ to "QQ 扫码",
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            channels.forEachIndexed { index, (channel, label) ->
                SegmentedButton(
                    selected = selectedChannel == channel,
                    enabled = !authBusy,
                    onClick = { selectedChannel = channel },
                    shape = SegmentedButtonDefaults.itemShape(index, channels.size),
                ) {
                    Text(label)
                }
            }
        }

        Box(
            modifier = Modifier
                .size(200.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White)
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                qrState?.isLoading == true -> CircularProgressIndicator()
                decodedBitmap != null -> Image(
                    bitmap = decodedBitmap,
                    contentDescription = "登录二维码",
                    modifier = Modifier.size(176.dp),
                    contentScale = ContentScale.Fit,
                )
                else -> Text(
                    text = qrState?.errorMessage ?: "等待生成二维码",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.DarkGray,
                )
            }
        }

        val statusText = qrState?.statusMessage.orEmpty().ifBlank {
            if (selectedChannel == ProviderQrLoginChannel.WeChat) {
                "请使用微信扫描二维码登录"
            } else {
                "请使用手机 QQ 扫描二维码登录"
            }
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = if (qrState?.errorMessage != null) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )

        OutlinedButton(
            onClick = { onStartQrLogin(selectedChannel) },
            enabled = !authBusy && qrState?.isLoading != true,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (qrState?.isExpired == true) "重新获取二维码" else "刷新二维码")
        }
    }
}

@Composable
internal fun ProviderSmsLoginPanel(
    provider: ProviderInfo,
    smsState: ProviderSmsLoginUiState?,
    authBusy: Boolean,
    onPhoneChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onSendCode: () -> Unit,
    onSubmitCode: () -> Unit,
    onCaptchaCompleted: () -> Unit,
    onDismissCaptcha: () -> Unit,
) {
    val state = smsState ?: ProviderSmsLoginUiState(providerId = provider.providerId)
    val captchaHandler = LocalSmsCaptchaVerificationHandler.current

    LaunchedEffect(state.pendingCaptchaUrl, state.pendingCaptchaUdid) {
        val url = state.pendingCaptchaUrl ?: return@LaunchedEffect
        val udid = state.pendingCaptchaUdid.orEmpty()
        if (captchaHandler != null) {
            captchaHandler(url, udid, onCaptchaCompleted, onDismissCaptcha)
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(FuoSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(FuoSpacing.md),
    ) {
        OutlinedTextField(
            value = state.phoneNumber,
            onValueChange = onPhoneChange,
            label = { Text("手机号") },
            placeholder = { Text("请输入 11 位手机号") },
            singleLine = true,
            enabled = !authBusy && !state.isSendingCode && !state.isSubmitting,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FuoSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.code,
                onValueChange = onCodeChange,
                label = { Text("短信验证码") },
                singleLine = true,
                enabled = !authBusy && !state.isSubmitting,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(FuoSpacing.xs))
            OutlinedButton(
                onClick = onSendCode,
                enabled = !authBusy && !state.isSendingCode && !state.isSubmitting && state.phoneNumber.isNotBlank(),
            ) {
                Text(
                    when {
                        state.isSendingCode -> "发送中"
                        state.codeSent -> "重新发送"
                        else -> "获取验证码"
                    },
                )
            }
        }
        state.errorMessage?.takeIf(String::isNotBlank)?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        state.statusMessage?.takeIf(String::isNotBlank)?.let { status ->
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.pendingCaptchaUrl != null && captchaHandler == null) {
            TextButton(onClick = onCaptchaCompleted) {
                Text("已完成安全验证，重新发送")
            }
        }
        Button(
            onClick = onSubmitCode,
            enabled = !authBusy &&
                !state.isSubmitting &&
                state.phoneNumber.isNotBlank() &&
                state.code.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (state.isSubmitting) "正在登录..." else "验证码登录")
        }
    }
}
