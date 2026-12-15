package com.arbdev.devbox.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arbdev.devbox.fileserver.FileServerManager
import com.arbdev.devbox.fileserver.HttpFileServer
import com.arbdev.devbox.ui.theme.DevBorder
import com.arbdev.devbox.ui.theme.DevError
import com.arbdev.devbox.ui.theme.DevOnSurface
import com.arbdev.devbox.ui.theme.DevOnSurfaceVariant
import com.arbdev.devbox.ui.theme.DevPrimary
import com.arbdev.devbox.ui.theme.DevSurface
import kotlinx.coroutines.launch

/**
 * Section File Manager & MCP di Dashboard.
 * Server default mati; nyala/mati hanya dari switch ini.
 */
@Composable
fun FileManagerSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by FileServerManager.state.collectAsStateWithLifecycle()
    var showRegenerateDialog by remember { mutableStateOf(false) }

    Text(
        text = "File Manager & MCP",
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        color = DevOnSurface
    )

    Spacer(modifier = Modifier.height(10.dp))

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = DevSurface),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, DevBorder)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            ControlRow(
                icon = Icons.Default.Folder,
                title = "Server File Manager",
                subtitle = when {
                    state.isStarting -> "Menyalakan server..."
                    state.isRunning -> "Listening on 127.0.0.1:${state.port}"
                    else -> "Mati (default mati tiap app start)"
                },
                isChecked = state.isRunning || state.isStarting,
                onCheckedChange = { enable ->
                    if (enable) {
                        scope.launch { FileServerManager.start(context) }
                    } else {
                        FileServerManager.stop()
                    }
                }
            )

            if (state.isStarting) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = DevPrimary,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Memeriksa home rootfs dan bind port...",
                        fontSize = 12.sp,
                        color = DevOnSurfaceVariant
                    )
                }
            }

            state.error?.let { error ->
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = error,
                    fontSize = 12.sp,
                    color = DevError
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Alamat lokal",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = DevOnSurfaceVariant
            )
            SelectionContainer {
                Text(
                    text = "http://127.0.0.1:${state.port}/  (web)  •  http://127.0.0.1:${state.port}/mcp  (MCP)",
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = DevOnSurface
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Cakupan folder",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = DevOnSurfaceVariant
            )
            SelectionContainer {
                Text(
                    text = state.homePath.ifBlank { "home/coder di rootfs aktif" },
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = DevOnSurface
                )
            }
            Text(
                text = "Hanya home/coder. Symlink keluar cakupan ditolak. " +
                    "Batas upload ${HttpFileServer.MAX_UPLOAD_BYTES / (1024 * 1024)} MB per file, " +
                    "baca/tulis teks MCP ${HttpFileServer.MAX_TEXT_BYTES / 1024} KB.",
                fontSize = 12.sp,
                color = DevOnSurfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Token akses",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = DevOnSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SelectionContainer(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.token.ifBlank { "(belum dibuat)" },
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = DevOnSurface
                    )
                }
                IconButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                            as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("DevBox file manager token", state.token)
                        )
                        Toast.makeText(context, "Token disalin", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Salin token",
                        tint = DevOnSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedButton(
                onClick = { showRegenerateDialog = true },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, DevBorder)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = DevOnSurface,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Ganti token",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DevOnSurface
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Akses via tunnel HTTPS",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = DevOnSurfaceVariant
            )
            Text(
                text = "Server hanya bind 127.0.0.1, tidak membuka LAN. Arahkan ingress " +
                    "Cloudflare Tunnel Anda ke http://127.0.0.1:${state.port}; HTTPS " +
                    "diterminasi Cloudflare. Buka hostname tunnel di browser lalu login " +
                    "dengan token di atas. Untuk MCP, pakai endpoint /mcp pada hostname " +
                    "yang sama dengan header Authorization: Bearer <token>.",
                fontSize = 12.sp,
                color = DevOnSurfaceVariant
            )
        }
    }

    if (showRegenerateDialog) {
        AlertDialog(
            onDismissRequest = { showRegenerateDialog = false },
            containerColor = DevSurface,
            title = {
                Text(
                    text = "Ganti token?",
                    fontWeight = FontWeight.Bold,
                    color = DevOnSurface
                )
            },
            text = {
                Text(
                    text = "Token lama dan semua sesi web yang sedang login langsung " +
                        "tidak berlaku. Klien MCP harus memakai token baru.",
                    color = DevOnSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        FileServerManager.regenerateToken(context)
                        showRegenerateDialog = false
                        Toast.makeText(context, "Token baru dibuat", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text(text = "Ganti token", color = DevPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRegenerateDialog = false }) {
                    Text(text = "Batal", color = DevOnSurfaceVariant)
                }
            }
        )
    }
}
