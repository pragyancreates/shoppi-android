"""Check the packaged manifest and the compiled FileProvider resource."""
import subprocess
import re
import sys
import xml.etree.ElementTree as ET

manifest, apk = sys.argv[1:]
android = "{http://schemas.android.com/apk/res/android}"
root = ET.parse(manifest)
permissions = {p.attrib[android + "name"] for p in root.findall("uses-permission")}
print("Release permissions:", sorted(permissions), flush=True)
assert {"android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.CAMERA", "android.permission.USE_BIOMETRIC"} <= permissions
app = root.find("application")
assert app.find("profileable") is None
assert app.get(android + "debuggable", "false") == "false"
assert app.get(android + "allowBackup") == "false"
assert app.get(android + "dataExtractionRules") and app.get(android + "fullBackupContent")
providers = [p for p in app.findall("provider")
             if p.get(android + "authorities") == "com.shoppi.app.fileprovider"]
provider, = providers
assert provider.get(android + "exported") == "false"
assert provider.get(android + "grantUriPermissions") == "true"
metadata, = provider.findall("meta-data")
assert metadata.get(android + "name") == "android.support.FILE_PROVIDER_PATHS"
resources = subprocess.check_output(["aapt2", "dump", "resources", apk], text=True)
resource_id, entry = re.findall(
    r"resource (0x[0-9a-f]+) (?:com\.shoppi\.app:)?xml/file_paths\b(.*?)(?=\n\s*resource |\Z)",
    resources, re.S)[0]
reference = metadata.get(android + "resource")
assert reference in ("@xml/file_paths", "@ref/" + resource_id, "@" + resource_id,
                     "@" + resource_id[2:]), reference
path, = [word for word in entry.split() if word.endswith(".xml")]
paths = ET.fromstring(subprocess.check_output(
    ["apkanalyzer", "resources", "xml", "--file", "/" + path, apk]))
expected = ["invoices", "receipts", "statements", "daybook", "purchase-orders"]
assert paths.tag == "paths" and len(paths) == len(expected)
for child in paths:
    assert child.tag == "cache-path"
    name = child.attrib["name"]
    expected.remove(name)
    assert child.attrib["path"] == name + "/"
print("Release FileProvider cache paths verified; no profiling or debugging.")
