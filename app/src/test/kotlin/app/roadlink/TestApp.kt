package app.roadlink

internal const val PORTRAIT = "w411dp-h891dp-xhdpi"
internal const val TALL = "w411dp-h2900dp-xhdpi"

class TestApp : RoadLinkApp() {
    override val container by lazy { AppContainer(this, TestSecretBox()) }
}
