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
import com.flappypilot.accessibility.GameTapService
import com.flappypilot.capture.ScreenCaptureService
import com.flappypilot.control.FlightController

class MainActivity : ComponentActivity() {
    private var pendingDiagnosticText: String = ""
    private val diagnosticExportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) {
                try {
                    contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(pendingDiagnosticText) }
                    FlightController.lastStatus = "Диагностический файл сохранён"
                } catch (e: Exception) {
                    FlightController.lastStatus = "Ошибка сохранения диагностики: " + e.javaClass.simpleName
                }
            }
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val intent = Intent(this, ScreenCaptureService::class.java)
                    .putExtra(ScreenCaptureService.EXTRA_CODE, result.resultCode)
                    .putExtra(ScreenCaptureService.EXTRA_DATA, result.data)
                ContextCompat.startForegroundService(this, intent)
            } else {
                FlightController.lastStatus = "Разрешение захвата не получено"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FlightController.loadSettings(this)
        Diagnostics.event("APP", "MainActivity opened")
        setContent { Screen() }
    }


    @Composable
    private fun Screen() {
        var enabled by remember { mutableStateOf(FlightController.autopilotEnabled) }
        var capture by remember { mutableStateOf(ScreenCaptureService.isRunning) }
        var status by remember { mutableStateOf(FlightController.lastStatus) }
        var confidence by remember { mutableFloatStateOf(0f) }
        var birdY by remember { mutableFloatStateOf(Float.NaN) }
        var gapY by remember { mutableFloatStateOf(Float.NaN) }

        var offset by remember { mutableFloatStateOf(FlightController.offsetFraction) }
        var cooldown by remember { mutableFloatStateOf(FlightController.cooldownMs.toFloat()) }
        var sMin by remember { mutableFloatStateOf(FlightController.capSMin.toFloat()) }
        var sMax by remember { mutableFloatStateOf(FlightController.capSMax.toFloat()) }
        var vMin by remember { mutableFloatStateOf(FlightController.capVMin.toFloat()) }
        var vMax by remember { mutableFloatStateOf(FlightController.capVMax.toFloat()) }
        var debug by remember { mutableStateOf(FlightController.debugOverlayEnabled) }

        fun saveSettings() {
            FlightController.saveSettings(
                this@MainActivity,
                FlightController.Settings(offset, cooldown.toLong(), sMin.toInt(), sMax.toInt(), vMin.toInt(), vMax.toInt(), debug)
            )
        }

        LaunchedEffect(Unit) {
            while (true) {
                capture = ScreenCaptureService.isRunning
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
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("FlappyPilot", style = MaterialTheme.typography.headlineLarge)
                Text("Экспериментальный прототип · требует проверки на устройстве")
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text("Состояние", style = MaterialTheme.typography.titleMedium)
                        Text(status)
                        Text("Кадров получено: ${FlightController.framesReceived}")
                        Text("Кадр: ${FlightController.frameInfo}")
                        Text("Уверенность: ${(confidence * 100).toInt()}%")
                        Text("Низ шапки + 1,7%: ${if (birdY.isFinite()) birdY.toInt() else "—"} · цель Y: ${if (gapY.isFinite()) gapY.toInt() else "—"}")
                        Text(Diagnostics.uiMetrics(), style = MaterialTheme.typography.bodySmall)
                    }
                }

                Button(
                    onClick = {
                        if (!capture) {
                            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            projectionLauncher.launch(manager.createScreenCaptureIntent())
                        } else {
                            FlightController.stopAutopilot("Захват остановлен пользователем")
                            stopService(Intent(this@MainActivity, ScreenCaptureService::class.java))
                            enabled = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (capture) "Остановить захват" else "1 · Разрешить захват экрана") }

                Button(
                    onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("2 · Открыть специальные возможности") }

                Text("Включи службу FlappyPilot в списке установленных служб. Она нужна для отправки касаний.", style = MaterialTheme.typography.bodySmall)

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("Автопилот", style = MaterialTheme.typography.titleLarge)
                        Text("Включай после проверки распознавания.", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { requested ->
                            if (requested && !ScreenCaptureService.isRunning) {
                                FlightController.lastStatus = "Сначала разреши захват экрана"
                                enabled = false
                            } else if (requested && !GameTapService.overlayReady) {
                                FlightController.lastStatus = "Подожди подключения службы специальных возможностей"
                                enabled = false
                            } else {
                                FlightController.updateAutopilotState(requested)
                                if (requested) GameTapService.instance?.updateOverlay(null, 0f, "Оверлей скрыт во время автопилота")
                                enabled = requested
                                FlightController.lastStatus = if (requested) "Автопилот включён · ожидание распознавания" else "Автопилот выключен пользователем"
                            }
                        }
                    )
                }

                HorizontalDivider()
                Text("Настройки распознавания и управления", style = MaterialTheme.typography.titleMedium)
                Text("Смещение цели: ${"%.3f".format(offset)} × высота кадра")
                Slider(value = offset, onValueChange = { offset = it; saveSettings() }, valueRange = -0.08f..0.12f)
                Text("Cooldown: ${cooldown.toInt()} мс")
                Slider(value = cooldown, onValueChange = { cooldown = it; saveSettings() }, valueRange = 60f..1000f)
                Text("Торцы · Saturation min: ${sMin.toInt()} / max: ${sMax.toInt()}")
                Slider(value = sMin, onValueChange = { sMin = minOf(it, sMax); saveSettings() }, valueRange = 0f..254f)
                Slider(value = sMax, onValueChange = { sMax = maxOf(it, sMin); saveSettings() }, valueRange = 0f..254f)
                Text("Торцы · Value min: ${vMin.toInt()} / max: ${vMax.toInt()}")
                Slider(value = vMin, onValueChange = { vMin = minOf(it, vMax); saveSettings() }, valueRange = 0f..255f)
                Slider(value = vMax, onValueChange = { vMax = maxOf(it, vMin); saveSettings() }, valueRange = 0f..255f)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Диагностический оверлей (виден при выключенном автопилоте)")
                    Switch(checked = debug, onCheckedChange = {
                        debug = it
                        saveSettings()
                        GameTapService.instance?.updateOverlay(
                            FlightController.latestDetection, FlightController.confidence,
                            if (it) FlightController.lastStatus else "Оверлей выключен"
                        )
                    })
                }

                OutlinedButton(
                    onClick = {
                        Diagnostics.event("EXPORT", "Запрошено сохранение отчёта")
                        pendingDiagnosticText = Diagnostics.export(this@MainActivity)
                        diagnosticExportLauncher.launch("FlappyPilot-diagnostics.txt")
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Сохранить диагностический файл") }

                OutlinedButton(
                    onClick = { Diagnostics.reset(); FlightController.lastStatus = "Диагностика очищена · готова к проверке" },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Начать новую диагностическую сессию") }

                OutlinedButton(onClick = { FlightController.reset() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Сбросить отслеживание")
                }
                Text("HSV: шапка 0–20° и 336–360°; торцы 172–208°. Геометрия пока задана долями всего кадра, игровое поле автоматически не калибруется. Оверлей можно включить только для сравнения кадров при выключенном автопилоте.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
