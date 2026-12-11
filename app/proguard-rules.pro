# The app has no reflection or serialization libraries (JSON goes through org.json by hand), so
# R8's defaults, the rules the AndroidX and CameraX libraries ship and the keep rules AAPT2
# generates for classes named in the manifest are all it needs, except for this:

# Credential transfer (androidx.credentials.providerevents) finds its Google Play services
# implementation by the class name in a manifest <meta-data> value and creates it by reflection,
# which R8 can't see; the library ships no rules for it. Without these, every transfer fails.
-keep class * implements androidx.credentials.providerevents.ProviderEventsApiProvider {
    public <init>(android.content.Context);
}
-keep class * implements androidx.credentials.providerevents.CredentialEventsProvider {
    public <init>();
}
-keep class * implements androidx.credentials.providerevents.DeviceSetupProvider {
    public <init>();
}
