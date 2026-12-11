package com.nous.camera.next.capture

import android.net.Uri

/** Only explicit laboratory captures, never arbitrary device images. */
internal data class LabPhoto(val uri: Uri, val label: String, val timestamp: Long)
