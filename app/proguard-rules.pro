# Keep readable line numbers in release crash stack traces (with mapping.txt for full deobfuscation)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve Kotlin metadata / annotations needed by kotlinx.serialization
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
