# Obfuscation: no name is part of the API, everything not referenced by the manifest can shrink.
-repackageclasses ''
-allowaccessmodification
-adaptclassstrings
-adaptresourcefilenames
-adaptresourcefilecontents

# Kotlin intrinsics and coroutine-style checks must survive.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-dontwarn kotlinx.**
-dontwarn org.jetbrains.annotations.**

# The licence object is reached only through code, but its token parsing uses regex on names
# computed at runtime: keep field order stable by not renaming the small data holders.
# lic is deliberately NOT kept: R8 renames it like the rest.
