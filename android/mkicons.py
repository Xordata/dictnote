# Generate mipmap PNGs from dictnote.ico
from PIL import Image
import os
src = r"U:\AISess\tinyasr\dictnote\dictnote.ico"
base = r"U:\AISess\tinyasr\dictnote-android\app\res"
sizes = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
img = Image.open(src)
for name, px in sizes.items():
    d = os.path.join(base, "mipmap-%s" % name)
    os.makedirs(d, exist_ok=True)
    im = img.resize((px, px), Image.LANCZOS)
    im.save(os.path.join(d, "ic_launcher.png"))
    print(name, px, "OK")
