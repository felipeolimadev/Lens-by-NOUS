package com.nous.camera.next

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.felipeserver.nous.designsystem.components.NousButton
import com.felipeserver.nous.designsystem.components.NousButtonStyle
import com.felipeserver.nous.designsystem.foundation.NousShapes
import com.felipeserver.nous.designsystem.foundation.NousSpacing
import com.felipeserver.nous.designsystem.foundation.NousTheme
import com.nous.camera.next.capture.LabPhoto
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun LabGallery(photos: List<LabPhoto>, showRecent: Boolean) {
    var opened by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<LabPhoto?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(NousSpacing.sm)) {
        if (showRecent) {
            Text("Fotos salvas · ${photos.size}", style = MaterialTheme.typography.titleMedium)
            if (photos.isEmpty()) Text("Nenhuma foto salva ainda.", style = MaterialTheme.typography.bodySmall)
            else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(NousSpacing.sm)) {
                photos.take(3).forEach { photo ->
                    Column(Modifier.weight(1f).clickable { selected=photo; opened=true }) {
                        LabThumbnail(photo, Modifier.fillMaxWidth().aspectRatio(1f), 256)
                        Text(photo.label, style = MaterialTheme.typography.labelSmall)
                    }
                }
                repeat((3-photos.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
            }
        }
        NousButton(onClick={selected=null; opened=true},enabled=photos.isNotEmpty(),
            style=NousButtonStyle.Secondary, modifier=Modifier.fillMaxWidth()) {
            Text("Ver grade de fotos (${photos.size})")
        }
    }
    if (opened) Dialog(onDismissRequest={ if(selected!=null) selected=null else opened=false },
        properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding().padding(NousSpacing.md), shape=NousShapes.panel) {
            Column(Modifier.fillMaxSize().padding(NousSpacing.md), verticalArrangement=Arrangement.spacedBy(NousSpacing.md)) {
                val item=selected
                Text(item?.label ?: "Fotos do laboratório · ${photos.size}", style=MaterialTheme.typography.titleLarge)
                NousButton(onClick={if(item!=null) selected=null else opened=false},style=NousButtonStyle.Secondary,
                    modifier=Modifier.fillMaxWidth()) { Text(if(item!=null) "Voltar à grade" else "Fechar galeria") }
                if(item!=null) LabThumbnail(item,Modifier.fillMaxWidth().weight(1f),1024,ContentScale.Fit)
                else LazyVerticalGrid(columns=GridCells.Adaptive(104.dp),modifier=Modifier.weight(1f),
                    horizontalArrangement=Arrangement.spacedBy(NousSpacing.sm),
                    verticalArrangement=Arrangement.spacedBy(NousSpacing.md)) {
                    items(photos,key={it.uri.toString()}) { photo ->
                        Column(Modifier.clickable { selected=photo }) {
                            LabThumbnail(photo,Modifier.fillMaxWidth().aspectRatio(1f),256)
                            Text(photo.label,style=MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

private fun decode(context: Context, photo: LabPhoto, limit: Int): Bitmap {
    val source=if(photo.uri.scheme=="file") ImageDecoder.createSource(File(checkNotNull(photo.uri.path)))
        else ImageDecoder.createSource(context.contentResolver,photo.uri)
    return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val size=info.size
        val scale=minOf(1.0,limit.toDouble()/maxOf(size.width,size.height).coerceAtLeast(1))
        decoder.setTargetSize((size.width*scale).roundToInt().coerceAtLeast(1),(size.height*scale).roundToInt().coerceAtLeast(1))
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
    }
}

@Composable
private fun LabThumbnail(photo: LabPhoto, modifier: Modifier, limit: Int, scale: ContentScale=ContentScale.Crop) {
    val context=LocalContext.current.applicationContext
    val bitmap by produceState<Bitmap?>(null,photo.uri,limit) {
        value=null
        try { value=withContext(Dispatchers.IO) { decode(context,photo,limit) } }
        catch(c:CancellationException) { throw c }
        catch(_:Exception) { value=null }
    }
    val image=bitmap
    Surface(modifier.clip(NousShapes.card),color=MaterialTheme.colorScheme.surfaceVariant) {
        if(image!=null) Image(image.asImageBitmap(),contentDescription=photo.label,contentScale=scale,
            modifier=Modifier.fillMaxSize())
        else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
            Text("Foto",style=MaterialTheme.typography.labelSmall)
        }
    }
}

@Preview(name="Laboratório vazio claro",showBackground=true)
@Composable private fun EmptyLight()=NousTheme(darkTheme=false) { LabGallery(emptyList(),true) }
@Preview(name="Laboratório vazio escuro",showBackground=true)
@Composable private fun EmptyDark()=NousTheme(darkTheme=true) { LabGallery(emptyList(),true) }
@Preview(name="Laboratório com fotos",showBackground=true)
@Composable private fun SavedPreview()=NousTheme { LabGallery((1..3).map {
    LabPhoto(android.net.Uri.parse("file:///preview/$it.jpg"),"Foto $it · verificada",it.toLong())
},true) }
