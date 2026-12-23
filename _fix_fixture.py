import io, sys
f = "app/src/test/java/com/example/yumoflatimagemanager/visual/CloudCenterScreenshotTest.kt"
s = open(f, encoding="utf-8").read()
old = "        status: CloudAccountStatus = CloudAccountStatus.ACTIVE,\n    ): CloudAccountUi = cloudAccountUi(\n        CloudAccount(\n            id = id,"
assert s.count(old) == 1, ("a", s.count(old))
s = s.replace(old, "        status: CloudAccountStatus = CloudAccountStatus.ACTIVE,\n        isPrimary: Boolean = false,\n    ): CloudAccountUi = cloudAccountUi(\n        CloudAccount(\n            id = id,")
old2 = "            usedBytes = usedGb?.times(gb),\n            status = status,"
assert s.count(old2) == 1, ("b", s.count(old2))
s = s.replace(old2, "            usedBytes = usedGb?.times(gb),\n            status = status,\n            isPrimary = isPrimary,")
open(f, "w", encoding="utf-8", newline="").write(s)
print("ok")