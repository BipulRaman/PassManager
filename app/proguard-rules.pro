# The app has no reflection or serialization libraries (JSON goes through org.json by hand), so
# R8's defaults, the rules the AndroidX and CameraX libraries ship and the keep rules AAPT2
# generates for classes named in the manifest are all it needs.
