# kotlinx.serialization ships its own consumer rules. Line numbers keep crash reports readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve runtime annotations and MainViewModel's SavedStateHandle constructor across AGP/Lifecycle upgrades.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers,allowobfuscation class io.github.brunoalumn.pinpoint.ui.MainViewModel {
    <init>(android.app.Application, androidx.lifecycle.SavedStateHandle);
}
