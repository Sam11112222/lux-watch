package com.luxwatch.gadget.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import com.luxwatch.gadget.CustomApiConfig

/** Which custom-API field is being edited (null = the settings list). */
enum class CustomField(val title: String, val hint: String, val password: Boolean = false) {
    BASE("连接地址", "http://192.168.31.141:8080/v1"),
    KEY("API Key", "填你自己的 Key", password = true),
    MODEL("模型名", "模型名称"),
    TRANSCRIBE_URL("转写地址（可空）", "空 = 地址/audio/transcriptions"),
    TRANSCRIBE_MODEL("转写模型", "whisper-1"),
}

fun CustomApiConfig.valueOf(field: CustomField): String = when (field) {
    CustomField.BASE -> baseUrl
    CustomField.KEY -> apiKey
    CustomField.MODEL -> model
    CustomField.TRANSCRIBE_URL -> transcribeUrl
    CustomField.TRANSCRIBE_MODEL -> transcribeModel
}

fun CustomApiConfig.with(field: CustomField, value: String): CustomApiConfig = when (field) {
    CustomField.BASE -> copy(baseUrl = value)
    CustomField.KEY -> copy(apiKey = value)
    CustomField.MODEL -> copy(model = value)
    CustomField.TRANSCRIBE_URL -> copy(transcribeUrl = value)
    CustomField.TRANSCRIBE_MODEL -> copy(transcribeModel = value)
}

class CustomApiActions(
    val onEdit: (CustomField) -> Unit,
    val onNotebookPreset: () -> Unit,
    val onTest: () -> Unit,
    val onClose: () -> Unit,
)

/** Custom OpenAI-compatible backend settings. The Key is never shown in full. */
@Composable
fun CustomApiScreen(
    config: CustomApiConfig,
    testResult: String?,
    testing: Boolean,
    actions: CustomApiActions,
) {
    ScalingLazyColumn(modifier = Modifier.fillMaxSize()) {
        item { ListHeader { Text("自定义 API") } }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text("我的笔记本（快捷填入）") },
                secondaryLabel = { Text("填地址和模型，Key 自己填") },
                onClick = actions.onNotebookPreset,
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        for (field in CustomField.entries) {
            item {
                val value = config.valueOf(field)
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(field.title) },
                    secondaryLabel = {
                        Text(
                            when {
                                value.isBlank() -> "未填，点按填写"
                                field.password -> "已填（…${value.takeLast(4)}）"
                                else -> value
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = { actions.onEdit(field) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
        }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (testing) "正在测试…" else "测试连接") },
                secondaryLabel = { Text("检查地址、Key 和模型") },
                onClick = actions.onTest,
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        if (testResult != null) item {
            Text(
                testResult,
                style = MaterialTheme.typography.caption2,
                textAlign = TextAlign.Center,
            )
        }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                label = { Text("返回") },
                onClick = actions.onClose,
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
    }
}
