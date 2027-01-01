package android.os;
/** Compile-time stub of the framework's @SystemApi class (not dexed; the real one is used at runtime). */
public abstract class UpdateEngineCallback {
    public abstract void onStatusUpdate(int status, float percent);
    public abstract void onPayloadApplicationComplete(int errorCode);
}
