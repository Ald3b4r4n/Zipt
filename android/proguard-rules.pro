# Bibliotecas de compressão: usam reflexão/ServiceLoader e têm dependências opcionais
# (zstd, brotli, asm, osgi, slf4j) que não existem no Android.
-keep class org.apache.commons.compress.** { *; }
-keep class org.tukaani.xz.** { *; }
-keep class com.github.junrar.** { *; }
-keep class net.lingala.zip4j.** { *; }
-dontwarn org.apache.commons.compress.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
-dontwarn org.slf4j.**
-dontwarn com.github.junrar.**
-dontwarn java.nio.file.**
-dontwarn javax.annotation.**
