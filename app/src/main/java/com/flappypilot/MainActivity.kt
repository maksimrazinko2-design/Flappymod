package com.flappypilot

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.flappypilot.Diagnostics
import com.flappypilot.capture.ScreenCaptureService
import com.flappypilot.control.FlightController

class MainActivity : ComponentActivity() {

    private var pendingDiagnosticText: String = ""

    private val diagnosticExportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) {
                try {
                    contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                        it.write(pendingDiagnosticText)
                    }
                    FlightController.lastStatus = "Диагностический файл сохранён"
                } catch (e: Exception) {
                    FlightController.lastStatus = "Ошибка сохранения диагностики: " + e.javaClass.simpleName
                }
            }
        }


    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                captureGranted = true
                val intent = Intent(this, ScreenCaptureService::class.java)
                    .putExtra(ScreenCaptureService.EXTRA_CODE, result.resultCode)
                    .putExtra(ScreenCaptureService.EXTRA_DATA, result.data)

                ContextCompat.startForegroundService(this, intent)
            } else {
                captureGranted = false
                FlightController.lastStatus = "Разрешение захвата не получено"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diagnostics.event("APP", "MainActivity opened")
        setContent { Screen() }
    }

    private var captureGranted by mutableStateOf(false)

    @Composable
    private fun Screen() {
        var enabled by remember { mutableStateOf(FlightController.autopilotEnabled) }
        val capture = captureGranted
        var status by remember { mutableStateOf(FlightController.lastStatus) }

        var confidence by remember { mutableFloatStateOf(0f) }
        var birdY by remember { mutableFloatStateOf(Float.NaN) }
        var gapY by remember { mutableFloatStateOf(Float.NaN) }

        LaunchedEffect(Unit) {
            while (true) {
                enabled = FlightController.autopilotEnabled
                status = FlightController.lastStatus
                confidence = FlightController.confidence
                birdY = FlightController.lastBirdY
                gapY = FlightController.lastGapY
                kotlinx.coroutines.delay(300)
            }
        }

        MaterialTheme {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("FlappyPilot", style = MaterialTheme.typography.headlineLarge)
                Text("Экспериментальный автопилот для Flappy Bird в Telegram Mini App")

                Card {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Состояние", style = MaterialTheme.typography.titleMedium)
                        Text(status)
                        Text("Кадров получено: ${FlightController.framesReceived}")
                        Text("Кадр: ${FlightController.frameInfo}")
                        Text("Уверенность: ${(confidence * 100).toInt()}%")
                        Text(
                            "Птица Y: ${if (birdY.isFinite()) birdY.toInt() else "—"} · " +
                            "центр прохода Y: ${if (gapY.isFinite()) gapY.toInt() else "—"}"
                        )
                    }
                }

                Button(
                    onClick = {
                        if (!capture) {
                            val manager = getSystemService(
                                Context.MEDIA_PROJECTION_SERVICE
                            ) as MediaProjectionManager

                            projectionLauncher.launch(
                                manager.createScreenCaptureIntent()
                            )
                        } else {
                            stopService(
                                Intent(this@MainActivity, ScreenCaptureService::class.java)
                            )
                            captureGranted = false
                            FlightController.autopilotEnabled = false
                            enabled = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (capture) "Остановить захват" else "1 · Разрешить захват экрана")
                }

                Button(
                    onClick = {
                        startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("2 · Открыть специальные возможности")
                }

                Text(
                    "Включи службу FlappyPilot в списке установленных служб. " +
                    "Она нужна для отправки касаний.",
                    style = MaterialTheme.typography.bodySmall
                )

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Автопилот", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "По умолчанию выключен. Включай только после проверки распознавания.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    Switch(
                        checked = enabled,
                        onCheckedChange = { requested ->
                            val serviceReady =
                                com.flappypilot.accessibility.GameTapService.overlayReady
                            if (requested && !captureGranted) {
                                FlightController.lastStatus = "Сначала разреши захват экрана"
                                enabled = false
                            } else if (requested && !serviceReady) {
                                FlightController.lastStatus = "Подожди подключения службы специальных возможностей"
                                enabled = false
                            } else {
                                FlightController.autopilotEnabled = requested
                                enabled = requested
                                FlightController.lastStatus = if (requested)
                                    "Автопилот включён · ожидание распознавания"
                                else "Автопилот выключен пользователем"
                            }
                        }
                    )
                }

                OutlinedButton(
                    onClick = {
                        Diagnostics.event("EXPORT", "Запрошено сохранение отчёта")
                        pendingDiagnosticText = Diagnostics.export(this@MainActivity)
                        diagnosticExportLauncher.launch("FlappyPilot-diagnostics.txt")
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("3 · Сохранить диагностический файл")
                }

                OutlinedButton(
                    onClick = {
                        Diagnostics.reset()
                        FlightController.lastStatus = "Диагностика очищена · готова к проверке"
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Начать новую диагностическую сессию")
                }

                Text(
                    "Начни новую сессию, включи захват, открой игру и попробуй автопилот 10–20 секунд. " +
                    "Вернись сюда и сохрани диагностический файл.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = { FlightController.reset() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Сбросить отслеживание")
                }

                Text(
                    "Детектор экспериментальный. Сначала проверь распознавание " +
                    "без включения автопилота.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
