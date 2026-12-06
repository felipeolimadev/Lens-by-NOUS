package com.nous.camera

import android.app.Application
import com.nous.camera.di.AppContainer
import org.opencv.android.OpenCVLoader

/**
 * Classe Application principal do NOUS-Camera responsavel por inicializar OpenCV local
 * e manter o container unico de dependencias offline.
 */
class NousApplication : Application() {

    val container: AppContainer by lazy {
        AppContainer(this)
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { OpenCVLoader.initLocal() }
        // Touch the process-level coordinator so Room recovery starts even when the
        // camera screen is never opened in this process. Its worker uses Dispatchers.IO.
        container.autoCaptureCoordinator
    }
}
