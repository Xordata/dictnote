# Add classes.dex + native lib into the aapt2-linked base.apk
import zipfile, sys, os
base, dex, so, out = sys.argv[1:5]
with zipfile.ZipFile(base, 'r') as zin, zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
    for item in zin.infolist():
        data = zin.read(item.filename)
        z.writestr(item, data)
    z.write(dex, 'classes.dex')
    z.write(so, 'lib/arm64-v8a/libdictnote_jni.so')
print('assembled', out)
