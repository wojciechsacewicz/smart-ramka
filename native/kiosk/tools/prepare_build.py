"""Generate Android build inputs without storing installation details in source."""
from datetime import date
import json
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET

output = Path("build/gen")
manifest = ET.parse("AndroidManifest.xml")
root = manifest.getroot()
namespace = root.attrib["package"]
application = os.getenv("RAMKA_APPLICATION_ID", namespace)
updater = os.getenv("RAMKA_UPDATER_ID", "")
origin = os.environ.get("RAMKA_ORIGIN", "")
lan = os.getenv("RAMKA_LAN_CONTROL", "0")

for name in [application, *([updater] if updater else [])]:
    if not re.fullmatch(r"[a-zA-Z]\w*(?:\.[a-zA-Z]\w*)+", name, re.ASCII):
        raise SystemExit("Invalid Android package name")
if not re.fullmatch(r"https://[a-z0-9-]+(?:[.][a-z0-9-]+)+", origin):
    raise SystemExit("Set RAMKA_ORIGIN to an HTTPS origin without a path")
if lan not in ("0", "1"):
    raise SystemExit("RAMKA_LAN_CONTROL must be 0 or 1")

android = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", android)
root.set("package", application)
today = date.today()
release = os.getenv("KIOSK_RELEASE", "1")
if not re.fullmatch(r"[1-9][0-9]?", release):
    raise SystemExit("KIOSK_RELEASE must be between 1 and 99")
version = today.strftime("%Y.%m.%d") + ("" if release == "1" else "." + release)
code = (today - date(2000, 1, 1)).days * 100 + int(release)
root.set(f"{{{android}}}versionName", version)
root.set(f"{{{android}}}versionCode", str(code))
(output / "version-name").write_text(version)
if updater:
    permission = ET.Element("uses-permission", {f"{{{android}}}name": updater + ".permission.SIGNAL_HEALTH"})
    root.insert(0, permission)
manifest.write(output / "AndroidManifest.xml", encoding="utf-8", xml_declaration=True)

limits = json.loads(Path("../../config/photo-limits.json").read_text())
(output / "PhotoLimits.java").write_text(f"""package {application};
final class PhotoLimits {{
  static final int MAX_SLIDES = {limits['maxSlides']};
  static final int MAX_NATIVE_DISPLAY_JSON_CHARS = {limits['maxNativeDisplayJsonChars']};
}}
""")
(output / "Deployment.java").write_text(f"""package {application};
final class Deployment {{
  static final String VERSION = "{version}";
  static final String ORIGIN = "{origin}";
  static final String UPDATER = "{updater}";
  static final boolean LAN_CONTROL = {"true" if lan == "1" else "false"};
}}
""")
(output / "application-id").write_text(application)
if application != namespace:
    for folder in ("src", "tests"):
        (output / folder).mkdir()
        for source in Path(folder).glob("*.java"):
            (output / source).write_text(source.read_text().replace(namespace, application))
