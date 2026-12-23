f = "app/src/test/java/com/example/yumoflatimagemanager/visual/CloudCenterScreenshotTest.kt"
s = open(f, encoding="utf-8").read()
# single OneDrive test: acc-1 becomes primary
old = "            account(\"acc-1\", CloudProvider.ONEDRIVE, \"小明的 OneDrive\", \"ming@outlook.com\", 1024L, 300L),\n        )\n        host {\n            CloudCenterContent("\nassert s.count(old) == 1, ("c", s.count(old))
new = "            account(\"acc-1\", CloudProvider.ONEDRIVE, \"小明的 OneDrive\", \"ming@outlook.com\", 1024L, 300L, isPrimary = true),\n        )\n        host {\n            CloudCenterContent("
s = s.replace(old, new)
# multi test: acc-1 primary
old2 = "            account(\"acc-1\", CloudProvider.ONEDRIVE, \"小明的 OneDrive\", \"ming@outlook.com\", 1024L, 300L),\n            account(\"acc-2\""
assert s.count(old2) == 1, ("d", s.count(old2))
s = s.replace(old2, "            account(\"acc-1\", CloudProvider.ONEDRIVE, \"小明的 OneDrive\", \"ming@outlook.com\", 1024L, 300L, isPrimary = true),\n            account(\"acc-2\"")
open(f, "w", encoding="utf-8", newline="").write(s)
print("ok")