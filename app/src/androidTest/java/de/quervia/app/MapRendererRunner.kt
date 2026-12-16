package de.quervia.app

import android.app.Application
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import org.maplibre.android.MapLibre
import org.maplibre.android.RenderingEngine
import org.maplibre.android.WellKnownTileServer

/**
 * Runs the device tests with MapLibre on OpenGL ES. On the emulator's gfxstream Vulkan driver two live maps (the main map
 * and the trip inset) deadlock the render threads now and then, which no real phone shows. The app ships with Vulkan, so
 * `-Pandroid.testInstrumentationRunnerArguments.mapRenderer=vulkan` runs the tests on it again.
 *
 * MapLibre fixes its renderer with the first `getInstance` in a process; the app's own calls after this one keep it.
 */
class MapRendererRunner : AndroidJUnitRunner() {
    private var renderer = RenderingEngine.Type.OPENGL

    override fun onCreate(arguments: Bundle?) {
        if (arguments?.getString("mapRenderer") == "vulkan") renderer = RenderingEngine.Type.VULKAN
        super.onCreate(arguments)
    }

    override fun callApplicationOnCreate(app: Application) {
        MapLibre.getInstance(app, null, WellKnownTileServer.MapLibre, renderer)
        super.callApplicationOnCreate(app)
    }
}
