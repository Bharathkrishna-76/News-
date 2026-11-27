package com.example

import android.app.Application
import android.util.Log
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.AppCheckProviderFactory
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class CityVoiceApp : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        initializeFirebaseAndAppCheck()
    }

    private fun initializeFirebaseAndAppCheck() {
        try {
            if (FirebaseApp.getApps(this).isEmpty()) {
                val options = FirebaseOptions.fromResource(this)
                if (options != null) {
                    FirebaseApp.initializeApp(this, options)
                } else {
                    FirebaseApp.initializeApp(this)
                }
            }
            val appCheck = FirebaseAppCheck.getInstance()
            val factory: AppCheckProviderFactory = if (BuildConfig.DEBUG) {
                // Loaded dynamically so debugImplementation is completely absent from release APKs
                try {
                    val debugFactoryClass = Class.forName(
                        "com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory"
                    )
                    val getInstance = debugFactoryClass.getMethod("getInstance")
                    getInstance.invoke(null) as AppCheckProviderFactory
                } catch (_: Throwable) {
                    PlayIntegrityAppCheckProviderFactory.getInstance()
                }
            } else {
                PlayIntegrityAppCheckProviderFactory.getInstance()
            }
            appCheck.installAppCheckProviderFactory(factory)
        } catch (e: Throwable) {
            if (BuildConfig.DEBUG) {
                Log.w("CityVoiceApp", "Firebase/AppCheck init note: ${e.message}")
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        val okHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                val reqBuilder = original.newBuilder()
                if (original.header("User-Agent").isNullOrBlank()) {
                    reqBuilder.header(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                    )
                }
                if (original.header("Accept").isNullOrBlank()) {
                    reqBuilder.header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                }
                chain.proceed(reqBuilder.build())
            }
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(okHttpClient)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "coil_image_cache"))
                    .maxSizeBytes(50L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    }
}
