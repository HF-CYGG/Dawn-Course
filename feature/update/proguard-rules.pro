# Keep Retrofit Interfaces
-keep interface com.dawncourse.feature.update.UpdateApi { *; }

# Keep Data Models (Gson)
-keep class com.dawncourse.feature.update.UpdateInfo { *; }
-keep class com.dawncourse.feature.update.UpdateType { *; }
-keep class com.dawncourse.feature.update.UpdateMirror { *; }
-keep class com.dawncourse.feature.update.UpdateAbiPackage { *; }

# Keep Generic Signatures (Crucial for Retrofit Call<T>)
-keepattributes Signature
-keepattributes *Annotation*
