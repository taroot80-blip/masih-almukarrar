# R8: تشويش أسماء الأصناف والدوال وتقليص ما لا يُستعمل.
-repackageclasses ''
-allowaccessmodification
-renamesourcefileattribute x
-keepattributes SourceFile,LineNumberTable

# جسر الواجهة: تبقى دالة post باسمها لتناديها الصفحة (AndroidBridge.post)
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
