package io.silencelen.andvari.core.iphone

/**
 * Where the shared code's test of the kit under screen capture (IphoneKitCapturedRowsTest) meets the model. The
 * entry's body is a call into the shared code that keeps what the comment says it MEANS; when the model's names
 * change, only this body changes. No meaning here changes without a written security review.
 */
internal object KitCaptureCoreSeam {
    /**
     * The phone's screen is captured ([captured] true: recorded, mirrored or shown over AirPlay) or no longer (false),
     * told to [model] exactly as the app tells it when its capture source changes. The kit rows the model builds from
     * then on follow it.
     */
    fun captured(model: IphoneTrustModel, captured: Boolean) {
        // The model's own call, the one the app makes at launch and on every change of its capture source
        // (IphoneModel.swift, from ScreenCapture.swift); it passes the state into the kit's rows.
        model.screenCaptured(captured)
    }
}
