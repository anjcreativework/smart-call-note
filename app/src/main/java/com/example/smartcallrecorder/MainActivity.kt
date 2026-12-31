package com.example.smartcallrecorder

import android.Manifest
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.io.File

class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var isUnlocked by remember { mutableStateOf(false) }

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (!isUnlocked) {
                        AppLockScreen(
                            onUnlockClick = {
                                authenticateUser(
                                    onSuccess = { isUnlocked = true },
                                    onNoHardware = { isUnlocked = true }
                                )
                            }
                        )
                    } else {
                        CallRecorderApp()
                    }
                }
            }
        }
    }

    private fun authenticateUser(onSuccess: () -> Unit, onNoHardware: () -> Unit) {
        try {
            val biometricManager = BiometricManager.from(this)
            val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
    
            when (biometricManager.canAuthenticate(authenticators)) {
                BiometricManager.BIOMETRIC_SUCCESS -> {
                    val executor = ContextCompat.getMainExecutor(this)
                    val prompt = BiometricPrompt(
                        this,
                        executor,
                        object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                super.onAuthenticationSucceeded(result)
                                onSuccess()
                            }
                        }
                    )
                    val promptInfo = BiometricPrompt.PromptInfo.Builder()
                        .setTitle("Unlock Smart Call Note")
                        .setSubtitle("Use your fingerprint, face, or phone PIN to access recordings")
                        .setAllowedAuthenticators(authenticators)
                        .build()
                    prompt.authenticate(promptInfo)
                }
                else -> onNoHardware()
            }
        } catch (e: Exception) {
            onNoHardware()
        }
    }
}

@Composable
fun AppLockScreen(onUnlockClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = "Locked",
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text("Recordings Locked", style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "Verify your identity to view and play your recordings.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(onClick = onUnlockClick) {
            Text("Unlock with Fingerprint / PIN")
        }
    }
}

@Composable
fun CallRecorderApp() {
    val context = LocalContext.current
    val categories = listOf("All", "StudioVoice", "Podcast", "Phone", "WhatsApp", "Messenger", "Telegram", "Viber", "SocialCall")
    var selectedCategory by remember { mutableStateOf("WhatsApp") }
    var filterCategory by remember { mutableStateOf("All") }
    var isRecording by remember { mutableStateOf(RecordingService.isRecording) }
    var floatingEnabled by remember { mutableStateOf(false) }
    var recordings by remember { mutableStateOf(FileUtils.getRecordings(context, filterCategory)) }
    var currentlyPlaying by remember { mutableStateOf<String?>(null) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    var fileToRename by remember { mutableStateOf<File?>(null) }
    var newFileName by remember { mutableStateOf("") }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    DisposableEffect(Unit) {
        onDispose { mediaPlayer?.release() }
    }

    if (fileToRename != null) {
        AlertDialog(
            onDismissRequest = { fileToRename = null },
            title = { Text("Rename Recording") },
            text = {
                OutlinedTextField(
                    value = newFileName,
                    onValueChange = { newFileName = it },
                    label = { Text("New file name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = fileToRename
                    if (target != null && newFileName.isNotBlank()) {
                        val cleanName = newFileName.trim().removeSuffix(".m4a")
                        val renamedFile = File(target.parent, "$cleanName.m4a")
                        if (target.renameTo(renamedFile)) {
                            recordings = FileUtils.getRecordings(context, filterCategory)
                        }
                    }
                    fileToRename = null
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { fileToRename = null }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text("Smart Call Note", style = MaterialTheme.typography.headlineMedium)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            "Turn on Loudspeaker during calls for best clarity. All recordings stay strictly on your device.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(16.dp))

        Text("Record as:", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            categories.filter { it != "All" && it != "SocialCall" }.forEach { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { selectedCategory = cat },
                    label = { Text(cat) }
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = {
                val intent = Intent(context, RecordingService::class.java)
                if (!isRecording) {
                    intent.action = RecordingService.ACTION_START
                    intent.putExtra(RecordingService.EXTRA_CATEGORY, selectedCategory)
                    ContextCompat.startForegroundService(context, intent)
                    isRecording = true
                } else {
                    intent.action = RecordingService.ACTION_STOP
                    context.startService(intent)
                    isRecording = false
                    recordings = FileUtils.getRecordings(context, filterCategory)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
        ) {
            Text(if (isRecording) "Stop Recording" else "Start Recording ($selectedCategory)")
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedButton(
            onClick = {
                if (!Settings.canDrawOverlays(context)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                } else {
                    val serviceIntent = Intent(context, FloatingWidgetService::class.java)
                    if (!floatingEnabled) {
                        context.startService(serviceIntent)
                        floatingEnabled = true
                    } else {
                        context.stopService(serviceIntent)
                        floatingEnabled = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (floatingEnabled) "Hide Floating Button" else "Show Floating Call Button")
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text("Saved Recordings", style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            categories.forEach { cat ->
                FilterChip(
                    selected = filterCategory == cat,
                    onClick = {
                        filterCategory = cat
                        recordings = FileUtils.getRecordings(context, filterCategory)
                    },
                    label = { Text(cat) }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(recordings, key = { it.absolutePath }) { file ->
                val isPlayingThis = currentlyPlaying == file.absolutePath
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(file.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${FileUtils.formatDate(file.lastModified())} • ${FileUtils.formatSize(file.length())}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = {
                                if (isPlayingThis) {
                                    mediaPlayer?.stop()
                                    mediaPlayer?.release()
                                    mediaPlayer = null
                                    currentlyPlaying = null
                                } else {
                                    mediaPlayer?.release()
                                    mediaPlayer = MediaPlayer().apply {
                                        setDataSource(file.absolutePath)
                                        prepare()
                                        start()
                                        setOnCompletionListener { currentlyPlaying = null }
                                    }
                                    currentlyPlaying = file.absolutePath
                                }
                            }) {
                                Icon(
                                    imageVector = if (isPlayingThis) Icons.Default.Stop else Icons.Default.PlayArrow,
                                    contentDescription = "Play or Stop"
                                )
                            }
                            IconButton(onClick = {
                                newFileName = file.name.removeSuffix(".m4a")
                                fileToRename = file
                            }) {
                                Icon(Icons.Default.Edit, contentDescription = "Rename")
                            }
                            IconButton(onClick = {
                                FileUtils.shareRecording(context, file)
                            }) {
                                Icon(Icons.Default.Share, contentDescription = "Share")
                            }
                            IconButton(onClick = {
                                if (isPlayingThis) {
                                    mediaPlayer?.release()
                                    mediaPlayer = null
                                    currentlyPlaying = null
                                }
                                if (file.delete()) {
                                    recordings = FileUtils.getRecordings(context, filterCategory)
                                }
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete")
                            }
                        }
                    }
                }
            }
        }
    }
}
