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
    }
}
