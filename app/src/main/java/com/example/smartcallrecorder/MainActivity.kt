package com.example.smartcallrecorder

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.io.File
import java.util.Locale
import kotlinx.coroutines.delay
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds

private val StudioBg = Color(0xFF0F172A)
private val StudioCard = Color(0xFF1E293B)
private val StudioAccent = Color(0xFF38BDF8)
private val StudioGreen = Color(0xFF10B981)
private val StudioRed = Color(0xFFEF4444)

private val StudioDarkScheme = darkColorScheme(
    primary = StudioAccent,
    background = StudioBg,
    surface = StudioCard,
    onBackground = Color.White,
    onSurface = Color.White,
    onSurfaceVariant = Color(0xFF94A3B8)
)

class MainActivity : FragmentActivity() {
    private val isUnlockedState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        MobileAds.initialize(this) {}
        AdManager.loadInterstitial(this)
        AdManager.loadRewarded(this)
        setContent {
            val isUnlocked by isUnlockedState
            MaterialTheme(colorScheme = StudioDarkScheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = StudioBg) {
                    if (!isUnlocked) {
                        AppLockScreen {
                            authenticateUser(
                                onSuccess = { isUnlockedState.value = true },
                                onNoHardware = { isUnlockedState.value = true }
                            )
                        }
                    } else {
                        CallRecorderApp()
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!RecordingService.isRecording) isUnlockedState.value = false
    }

    private fun authenticateUser(onSuccess: () -> Unit, onNoHardware: () -> Unit) {
        try {
            val manager = BiometricManager.from(this)
            val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            if (manager.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS) {
                val prompt = BiometricPrompt(
                    this,
                    ContextCompat.getMainExecutor(this),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            super.onAuthenticationSucceeded(result)
                            onSuccess()
                        }
                    }
                )
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Unlock Smart Call Note")
                    .setSubtitle("Verify to access studio recordings")
                    .setAllowedAuthenticators(authenticators)
                    .build()
                prompt.authenticate(info)
            } else {
                onNoHardware()
            }
        } catch (_: Exception) {
            onNoHardware()
        }
    }
}

@Composable
fun AppLockScreen(onUnlockClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.size(80.dp).clip(CircleShape).background(StudioCard),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(36.dp), tint = StudioAccent)
        }
        Spacer(Modifier.height(20.dp))
        Text("Smart Call Note Studio", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Your recordings are protected on this device.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        Button(onClick = onUnlockClick, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
            Text("Unlock Studio", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun BannerAdView() {
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(52.dp),
        factory = { context ->
            AdView(context).apply {
                setAdSize(AdSize.BANNER)
                adUnitId = AdManager.BANNER_ID
                loadAd(AdRequest.Builder().build())
            }
        }
    )
}

@Composable
fun CallRecorderApp() {
    val context = LocalContext.current
    val activity = context as? Activity

    var selectedQuality by remember { mutableStateOf("1080p") }
    var selectedFps by remember { mutableIntStateOf(60) }
    var recordMicAudio by remember { mutableStateOf(true) }
    val isScreenRecording by ScreenRecordService.isRecordingFlow.collectAsState()

    val mediaProjectionManager = remember {
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }

    val screenCaptureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val screenIntent = Intent(context, ScreenRecordService::class.java).apply {
                action = ScreenRecordService.ACTION_START
                putExtra(ScreenRecordService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenRecordService.EXTRA_DATA, result.data)
                putExtra(ScreenRecordService.EXTRA_QUALITY, selectedQuality)
                putExtra(ScreenRecordService.EXTRA_FPS, selectedFps)
                putExtra(ScreenRecordService.EXTRA_AUDIO, recordMicAudio)
            }
            ContextCompat.startForegroundService(context, screenIntent)
        }
    }
    val categories = listOf("All", "StudioVoice", "Podcast", "Phone", "WhatsApp", "Messenger", "Telegram", "Viber", "SocialCall")
    var selectedCategory by remember { mutableStateOf("StudioVoice") }
    var filterCategory by remember { mutableStateOf("All") }

    val isRecording by RecordingService.isRecordingFlow.collectAsState()
    val isPaused by RecordingService.isPausedFlow.collectAsState()
    val elapsedSec by RecordingService.elapsedSecondsFlow.collectAsState()
    val amplitude by RecordingService.amplitudeFlow.collectAsState()

    var gainBoost by remember { mutableFloatStateOf(1.5f) }
    var proUnlocked by remember { mutableStateOf(false) }
    var noiseGateOn by remember { mutableStateOf(true) }
    var floatingEnabled by remember { mutableStateOf(false) }
    var recordings by remember { mutableStateOf(FileUtils.getRecordings(context, filterCategory)) }
    var selectedLibraryTab by remember { mutableIntStateOf(0) } // 0 = Call Audio, 1 = Screen Videos
    var videoRecordings by remember { mutableStateOf(VideoUtils.getScreenRecordings(context)) }
    var currentlyPlaying by remember { mutableStateOf<String?>(null) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var fileToRename by remember { mutableStateOf<File?>(null) }
    var newFileName by remember { mutableStateOf("") }

    var pendingDeleteFile by remember { mutableStateOf<File?>(null) }
    val deleteRequestLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            recordings = FileUtils.getRecordings(context, filterCategory)
        }
        pendingDeleteFile = null
    }

    val videoDeleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            videoRecordings = VideoUtils.getScreenRecordings(context)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    LaunchedEffect(isScreenRecording, selectedLibraryTab) {
        if (!isScreenRecording) {
            delay(600)
            videoRecordings = VideoUtils.getScreenRecordings(context)
        }
    }

    LaunchedEffect(isRecording) {
        if (!isRecording) {
            delay(350)
            recordings = FileUtils.getRecordings(context, filterCategory)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            mediaPlayer?.release()
            mediaPlayer = null
        }
    }

    if (fileToRename != null) {
        AlertDialog(
            onDismissRequest = { fileToRename = null },
            containerColor = StudioCard,
            title = { Text("Rename Recording") },
            text = {
                OutlinedTextField(
                    value = newFileName,
                    onValueChange = { newFileName = it },
                    label = { Text("File name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = fileToRename
                    if (target != null && newFileName.isNotBlank()) {
                        val extension = target.extension.lowercase().let { if (it.isBlank()) "wav" else it }
                        val cleanName = newFileName.trim().removeSuffix(".wav").removeSuffix(".m4a")
                        val destination = File(target.parentFile, "$cleanName.$extension")
                        if (cleanName.isNotBlank() && !destination.exists() && target.renameTo(destination)) {
                            recordings = FileUtils.getRecordings(context, filterCategory)
                        }
                    }
                    fileToRename = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { fileToRename = null }) { Text("Cancel") } }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioBg)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(16.dp)
            .padding(bottom = 24.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Smart Call Note", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Studio HD Recorder • 100% Local", style = MaterialTheme.typography.bodySmall, color = StudioAccent)
            }
            IconButton(onClick = {
                if (!Settings.canDrawOverlays(context)) {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    )
                } else {
                    val widgetIntent = Intent(context, FloatingWidgetService::class.java)
                    if (!floatingEnabled) {
                        context.startService(widgetIntent)
                        floatingEnabled = true
                    } else {
                        context.stopService(widgetIntent)
                        floatingEnabled = false
                    }
                }
            }) {
                Icon(
                    imageVector = if (floatingEnabled) Icons.Default.LayersClear else Icons.Default.Layers,
                    contentDescription = "Floating Call Button",
                    tint = if (floatingEnabled) StudioGreen else Color.White
                )
            }
        }

        Button(
            onClick = {
                val helperPageUrl = "https://app.anjcreativework.lk"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(helperPageUrl))
                context.startActivity(intent)
            },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2DD4BF)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text(
                text = "Download Smart Call Helper",
                color = Color(0xFF0F172A),
                fontWeight = FontWeight.Bold
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 0.dp, vertical = 8.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "HD Screen Recorder",
                    color = Color(0xFF38BDF8),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf("720p", "1080p").forEach { resolution ->
                        FilterChip(
                            selected = selectedQuality == resolution,
                            onClick = { if (!isScreenRecording) selectedQuality = resolution },
                            enabled = !isScreenRecording,
                            label = { Text(resolution) }
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    listOf(30, 60).forEach { frameRate ->
                        FilterChip(
                            selected = selectedFps == frameRate,
                            onClick = { if (!isScreenRecording) selectedFps = frameRate },
                            enabled = !isScreenRecording,
                            label = { Text("$frameRate FPS") }
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Record Microphone Audio", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                    Switch(
                        checked = recordMicAudio,
                        onCheckedChange = { if (!isScreenRecording) recordMicAudio = it },
                        enabled = !isScreenRecording
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        if (!isScreenRecording) {
                            screenCaptureLauncher.launch(
                                mediaProjectionManager.createScreenCaptureIntent()
                            )
                        } else {
                            val stopIntent = Intent(context, ScreenRecordService::class.java).apply {
                                action = ScreenRecordService.ACTION_STOP
                            }
                            context.startService(stopIntent)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isScreenRecording) Color(0xFFEF4444) else Color(0xFF2DD4BF)
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (isScreenRecording) {
                            "Stop Screen Recording"
                        } else {
                            "Start Recording ($selectedQuality • $selectedFps FPS)"
                        },
                        color = if (isScreenRecording) Color.White else Color(0xFF0F172A),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = StudioCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val minutes = elapsedSec / 60
                val seconds = elapsedSec % 60
                Text(
                    text = String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds),
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isRecording && !isPaused) StudioRed else Color.White
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { if (isRecording && !isPaused) amplitude else 0f },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                    color = if (amplitude > 0.85f) StudioRed else StudioGreen,
                    trackColor = StudioBg
                )
                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Mic Gain: ${String.format(Locale.getDefault(), "%.1f", gainBoost)}x", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Noise Gate", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(6.dp))
                        Switch(checked = noiseGateOn, onCheckedChange = { noiseGateOn = it }, enabled = !isRecording)
                    }
                }
                Slider(value = gainBoost, onValueChange = { gainBoost = it }, valueRange = 1.0f..3.0f, enabled = !isRecording)

                if (!proUnlocked) {
                    TextButton(onClick = {
                        if (activity != null) AdManager.showRewarded(activity) { proUnlocked = true; gainBoost = 2.5f }
                    }) {
                        Icon(Icons.Default.Star, contentDescription = null, tint = Color(0xFFFACC15), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Watch Ad • Unlock Pro Gain", color = Color(0xFFFACC15), fontSize = 12.sp)
                    }
                } else {
                    Text("Pro Gain Active ✓", color = StudioGreen, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isRecording) {
                        OutlinedButton(
                            onClick = {
                                val action = if (isPaused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE
                                context.startService(Intent(context, RecordingService::class.java).setAction(action))
                            },
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (isPaused) "Resume" else "Pause")
                        }
                    }

                    Button(
                        onClick = {
                            val hasMicrophonePermission = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED

                            if (!hasMicrophonePermission) {
                                permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                return@Button
                            }

                            val intent = Intent(context, RecordingService::class.java)
                            if (!isRecording) {
                                intent.action = RecordingService.ACTION_START
                                intent.putExtra(RecordingService.EXTRA_CATEGORY, selectedCategory)
                                intent.putExtra(RecordingService.EXTRA_GAIN, gainBoost)
                                intent.putExtra(RecordingService.EXTRA_NOISE_GATE, noiseGateOn)
                                ContextCompat.startForegroundService(context, intent)
                            } else {
                                intent.action = RecordingService.ACTION_STOP
                                context.startService(intent)
                                if (activity != null) AdManager.showInterstitialEvery3rdSave(activity)
                            }
                        },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = if (isRecording) StudioRed else StudioAccent)
                    ) {
                        Icon(if (isRecording) Icons.Default.Stop else Icons.Default.Mic, contentDescription = null, tint = Color.Black)
                        Spacer(Modifier.width(6.dp))
                        Text(if (isRecording) "Stop" else "Record", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            categories.filter { it != "All" }.forEach { category ->
                FilterChip(
                    selected = selectedCategory == category,
                    onClick = { selectedCategory = category },
                    label = { Text(category) },
                    enabled = !isRecording
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("Library (${recordings.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))

        TabRow(
            selectedTabIndex = selectedLibraryTab,
            containerColor = Color(0xFF1E293B),
            contentColor = Color(0xFF2DD4BF),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 0.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(12.dp))
        ) {
            Tab(
                selected = selectedLibraryTab == 0,
                onClick = { selectedLibraryTab = 0 },
                text = {
                    Text(
                        "Call Audio (${recordings.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            )
            Tab(
                selected = selectedLibraryTab == 1,
                onClick = {
                    selectedLibraryTab = 1
                    videoRecordings = VideoUtils.getScreenRecordings(context)
                },
                text = {
                    Text(
                        "Screen Videos (${videoRecordings.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            )
        }

        if (selectedLibraryTab == 0) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                categories.forEach { category ->
                    FilterChip(
                        selected = filterCategory == category,
                        onClick = {
                            filterCategory = category
                            recordings = FileUtils.getRecordings(context, category)
                        },
                        label = { Text(category) }
                    )
                }
            }

            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                recordings.forEach { file ->
                    val playingThis = currentlyPlaying == file.absolutePath
                    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = StudioCard)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = {
                                if (playingThis) {
                                    mediaPlayer?.stop()
                                    mediaPlayer?.release()
                                    mediaPlayer = null
                                    currentlyPlaying = null
                                } else {
                                    mediaPlayer?.release()
                                    try {
                                        mediaPlayer = MediaPlayer().apply {
                                            setDataSource(context, Uri.fromFile(file))
                                            prepare()
                                            start()
                                            setOnCompletionListener {
                                                currentlyPlaying = null
                                                release()
                                                mediaPlayer = null
                                            }
                                        }
                                        currentlyPlaying = file.absolutePath
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                        mediaPlayer?.release()
                                        mediaPlayer = null
                                        currentlyPlaying = null
                                    }
                                }
                            }) {
                                Icon(
                                    imageVector = if (playingThis) Icons.Default.StopCircle else Icons.Default.PlayCircle,
                                    contentDescription = "Play",
                                    tint = StudioAccent,
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                                Text(file.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
                                Text(
                                    "${FileUtils.formatDate(file.lastModified())} • ${FileUtils.formatSize(file.length())}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = {
                                newFileName = file.name.substringBeforeLast(".")
                                fileToRename = file
                            }) { Icon(Icons.Default.Edit, contentDescription = "Rename", modifier = Modifier.size(20.dp)) }
                            IconButton(onClick = { FileUtils.shareRecording(context, file) }) {
                                Icon(Icons.Default.Share, contentDescription = "Share", modifier = Modifier.size(20.dp))
                            }
                            IconButton(onClick = {
                                if (playingThis) {
                                    mediaPlayer?.release()
                                    mediaPlayer = null
                                    currentlyPlaying = null
                                }
    
                                if (FileUtils.deleteRecording(context, file)) {
                                    recordings = FileUtils.getRecordings(context, filterCategory)
                                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    try {
                                        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                                        val selection = "${MediaStore.Audio.Media.DATA}=?"
                                        val selectionArgs = arrayOf(file.absolutePath)
                                        context.contentResolver.query(
                                            uri,
                                            arrayOf(MediaStore.Audio.Media._ID),
                                            selection,
                                            selectionArgs,
                                            null
                                        )?.use { cursor ->
                                            if (cursor.moveToFirst()) {
                                                val id = cursor.getLong(0)
                                                val contentUri = ContentUris.withAppendedId(uri, id)
                                                val pendingIntent = MediaStore.createDeleteRequest(
                                                    context.contentResolver,
                                                    listOf(contentUri)
                                                )
                                                pendingDeleteFile = file
                                                deleteRequestLauncher.launch(
                                                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                                                )
                                            }
                                        }
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                    }
                                }
                            }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete",
                                    tint = Color(0xFFEF4444),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        } else {
            if (videoRecordings.isEmpty()) {
                Text(
                    text = "No screen recordings yet. Start recording above!",
                    color = Color(0xFF94A3B8),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(16.dp)
                )
            } else {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Saved Screen Recordings",
                    color = Color(0xFF38BDF8),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 0.dp, vertical = 8.dp)
                )
    
                videoRecordings.forEach { videoFile ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = videoFile.name,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    maxLines = 1
                                )
                                Text(
                                    text = "${videoFile.length() / (1024 * 1024)} MB",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp
                                )
                            }
    
                            IconButton(onClick = {
                                try {
                                    val uri = androidx.core.content.FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        videoFile
                                    )
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "video/mp4")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }
                            }) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = "Play Video",
                                    tint = Color(0xFF2DD4BF)
                                )
                            }
    
                            IconButton(onClick = {
                                if (VideoUtils.deleteVideo(context, videoFile)) {
                                    videoRecordings = VideoUtils.getScreenRecordings(context)
                                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    try {
                                        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                                        val selection = "${MediaStore.Video.Media.DATA}=?"
                                        val selectionArgs = arrayOf(videoFile.absolutePath)
                                        context.contentResolver.query(
                                            collection,
                                            arrayOf(MediaStore.Video.Media._ID),
                                            selection,
                                            selectionArgs,
                                            null
                                        )?.use { cursor ->
                                            if (cursor.moveToFirst()) {
                                                val id = cursor.getLong(0)
                                                val contentUri = ContentUris.withAppendedId(collection, id)
                                                val pendingIntent = MediaStore.createDeleteRequest(
                                                    context.contentResolver,
                                                    listOf(contentUri)
                                                )
                                                videoDeleteLauncher.launch(
                                                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                                                )
                                            }
                                        }
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                    }
                                }
                            }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete Video",
                                    tint = Color(0xFFEF4444)
                                )
                            }
                        }
                    }
                }
            }
        }

        BannerAdView()
    }
}
