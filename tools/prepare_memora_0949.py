from pathlib import Path, PurePosixPath
import hashlib, shutil, tempfile, zipfile, subprocess, json, stat

root=Path.cwd()
baseline=root/"Memora_0.9.48_GitHub.zip"
out=root/"Memora_0.9.49_GitHub.zip"
workflow=root/".github/workflows/memora-0949-prepared-build.yml"
runner=root/"tools/run_memora_0949_android_tests.sh"
assert subprocess.check_output(["git","hash-object",str(baseline)],text=True).strip()=="8f4d2d11efa2d8cbf36885984b0aacabfbb48028"
sha=lambda b: hashlib.sha256(b).hexdigest()
with tempfile.TemporaryDirectory() as temp:
    p=Path(temp)
    with zipfile.ZipFile(baseline) as z:
        assert z.testzip() is None
        paths=set()
        for i in z.infolist():
            rel=PurePosixPath(i.filename)
            assert not rel.is_absolute() and ".." not in rel.parts and "\\" not in i.filename
            assert not stat.S_ISLNK(i.external_attr >> 16)
            assert i.filename not in paths, i.filename
            paths.add(i.filename)
        z.extractall(p)
    latest={}
    counts={}
    for n in range(1,6):
        d=root/f"stage{n}/overlay"
        files=sorted(f for f in d.rglob("*") if f.is_file())
        assert files
        counts[n]=len(files)
        for f in files:
            rel=f.relative_to(d)
            dest=p/rel
            dest.parent.mkdir(parents=True,exist_ok=True)
            shutil.copyfile(f,dest)
            latest[rel.as_posix()]={"stage":n,"sha256":sha(f.read_bytes())}
    for rel,meta in latest.items():
        assert sha((p/rel).read_bytes())==meta["sha256"]
    # The old embedded workflow targets the 0.9.48 baseline. Replace with external prepared ZIP workflow,
    # which is delivered alongside this archive and must not be auto-triggered in an extracted source tree.
    old=p/".github/workflows/android-build.yml"
    if old.is_file(): old.unlink()
    docs=p/"docs/tree"
    docs.mkdir(parents=True,exist_ok=True)
    for n in range(1,5):
        shutil.copyfile(root/f"stage{n}/README.md",docs/f"STAGE-{n}.md")
    shutil.copyfile(root/"stage5/AUDIT.md",docs/"AUDIT.md")
    shutil.copyfile(workflow,docs/"memora-0949-final.yml")
    shutil.copyfile(runner,p/"tools/run_memora_0949_android_tests.sh")
    (p/"gradlew").chmod(0o755)
    (p/"tools/run_memora_0949_android_tests.sh").chmod(0o755)
    mandatory=["gradlew","gradlew.bat","settings.gradle.kts","gradle/wrapper/gradle-wrapper.jar","gradle/wrapper/gradle-wrapper.properties","app/build.gradle.kts","app/src/main/AndroidManifest.xml","app/keystore/memora-test-debug.jks","app/schemas/com.memora.app.data.local.AppDatabase/3.json","tools/run_memora_0949_android_tests.sh"]
    for rel in mandatory:
        assert (p/rel).is_file() and (p/rel).stat().st_size>0,rel
    gradle=(p/"app/build.gradle.kts").read_text()
    assert 'versionCode = 70' in gradle and 'versionName = "0.9.49"' in gradle
    app=p/"app/src/main/java/com/memora/app"
    assert 'version = 11,' in (app/"data/local/AppDatabase.kt").read_text()
    for rel in ["data/local/MemoryTreeDao.kt","data/local/MemoryTreeEntities.kt","data/repository/MemoryTreeRepository.kt","ui/components/MemoryTreeScene.kt","ui/components/MemoryTreeGeometry.kt","ui/screens/MemoryOccurrenceScreen.kt","ui/screens/MemoryTreasureScreen.kt","export/MemoryTreeBackupCodec.kt"]:
        assert (app/rel).is_file(),rel
    assert 'put("schemaVersion", 8)' in (app/"export/ExportManager.kt").read_text()
    for name in ["MemoryTreeRoomTest.kt","MemoryTreeOccurrenceTest.kt","MemoryTreeBackupTest.kt","MemoryTreeScaleTest.kt"]:
        assert any((p/"app/src/androidTest").rglob(name)),name
    assert 'script: bash "$PROJECT_DIR/tools/run_memora_0949_android_tests.sh"' in workflow.read_text()
    assert "build-control/START-0949" in workflow.read_text()
    assert "connectedDebugAndroidTest" in runner.read_text()
    (docs/"OVERLAYS.json").write_text(json.dumps(latest,indent=2,sort_keys=True)+"\n")
    files=sorted(f for f in p.rglob("*") if f.is_file())
    # No Gradle build or machine-local files are allowed in the prepared archive.
    for f in files:
        rel=f.relative_to(p)
        assert not any(x in (".git",".gradle","build") for x in rel.parts),rel
        assert f.name!="local.properties",rel
    (p/"SOURCE-SHA256SUMS.txt").write_text("".join(f"{sha(f.read_bytes())}  {f.relative_to(p).as_posix()}\n" for f in files))
    files=sorted(f for f in p.rglob("*") if f.is_file())
    with zipfile.ZipFile(out,"w",zipfile.ZIP_DEFLATED,compresslevel=9) as z:
        for f in files:
            rel=f.relative_to(p).as_posix()
            info=zipfile.ZipInfo(rel,date_time=(2026,11,28,0,0,0))
            info.compress_type=zipfile.ZIP_DEFLATED
            info.create_system=3
            info.external_attr=(0o100755 if rel in ("gradlew","tools/run_memora_0949_android_tests.sh") else 0o100644)<<16
            z.writestr(info,f.read_bytes(),compress_type=zipfile.ZIP_DEFLATED,compresslevel=9)
    with zipfile.ZipFile(out) as z:
        assert z.testzip() is None
        assert len(z.namelist())==len(files)
        for line in z.read("SOURCE-SHA256SUMS.txt").decode().splitlines():
            digest,name=line.split("  ",1)
            assert sha(z.read(name))==digest,name
    digest=sha(out.read_bytes())
    (root/(out.name+".sha256")).write_text(f"{digest}  {out.name}\n")
    shutil.copyfile(workflow,root/"memora-0949-final.yml")
    report=[
      "# Memora 0.9.49 — source preparation report",
      "", "No Android build, Gradle task, emulator or APK generation was performed.",
      "", "Baseline: 0.9.48 (verified Git blob 8f4d2d11efa2d8cbf36885984b0aacabfbb48028).",
      f"All five overlays applied in order: {counts}.",
      f"Unique overlay paths verified: {len(latest)}.",
      f"ZIP file count: {len(files)}.",
      f"ZIP bytes: {out.stat().st_size}.",
      f"SHA-256: {digest}.",
      "Per-file SHA-256 verification: PASS. ZIP CRC/integrity verification: PASS.",
      "Version 0.9.49 / code 70 / Room 11 / backup 8: PASS (static).",
      "Gradle wrapper, test sources, Android manifest and stable debug signing file: present.",
      "YML: single-shell absolute-path test runner; KVM/TCG fallback; manual or explicit START trigger only.",
      "Prior automatic 0.9.48 workflow removed from standalone source ZIP.",
      "Build and runtime tests remain pending. Source preparation does not certify application behavior.",
      "Original reference visual fidelity and device performance remain unverified.",
      "No main-branch changes.",
    ]
    (root/"PREPARATION-REPORT.md").write_text("\n".join(report)+"\n")
    print("\n".join(report))
