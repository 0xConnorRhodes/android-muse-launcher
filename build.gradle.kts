plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    // Python-in-the-app runtime for the vendored muse-gadget-sdk. 17.0.0 is
    // the version muse-gadget-everywhere pairs with; its supported AGP range
    // (7.3-9.4) covers this repo's AGP 8.7.3.
    id("com.chaquo.python") version "17.0.0" apply false
}
