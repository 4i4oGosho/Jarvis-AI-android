// Stand-ins for the apps that the test phone cannot have, because they want an account. Never part of the published app.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "bg.gerdjika.stub"
    compileSdk = 35
    defaultConfig {
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1"
    }
    flavorDimensions += "who"
    productFlavors {
        create("ytmusic") { dimension = "who"; applicationId = "bg.gerdjika.stub.music"; resValue("string", "name", "Test Music") }
        create("spotify") { dimension = "who"; applicationId = "com.spotify.music"; resValue("string", "name", "Spotify") }
        create("tube") { dimension = "who"; applicationId = "bg.gerdjika.stub.tube"; resValue("string", "name", "Test Tube") }
        create("viber") { dimension = "who"; applicationId = "com.viber.voip"; resValue("string", "name", "Viber") }
        create("insta") { dimension = "who"; applicationId = "com.instagram.android"; resValue("string", "name", "Instagram") }
        create("bank") { dimension = "who"; applicationId = "bg.gerdjika.stub.bank"; resValue("string", "name", "Test Bank") }
        create("waze") { dimension = "who"; applicationId = "com.waze"; resValue("string", "name", "Waze") }
        create("film") { dimension = "who"; applicationId = "bg.gerdjika.stub.film"; resValue("string", "name", "Web Video") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
