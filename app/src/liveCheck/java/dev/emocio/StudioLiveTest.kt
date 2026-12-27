package dev.emocio
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Intent
import android.view.*
import android.widget.*
import org.junit.Test

class StudioLiveTest {
 @Test fun test() {
  org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("studio")=="yes")
  val inst=InstrumentationRegistry.getInstrumentation()
  val activity=inst.startActivitySync(Intent(inst.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
  fun views(view:View):List<View> = if(view is ViewGroup)(0 until view.childCount).flatMap{views(view.getChildAt(it))}else listOf(view)
  fun until(label:String, check:()->Boolean){
   repeat(if (label=="DOCKER") 940 else 320){
    var ok=false
    inst.runOnMainSync{ ok=check() }
    if(ok)return
    Thread.sleep(500)
   }
   error("Timeout "+label+" "+LocalRuntime.state.phase+" "+LocalRuntime.state.browser)
  }
  fun tap(id:Int) {
   until("button "+id){views(activity.window.decorView).filterIsInstance<Button>().firstOrNull{it.text==activity.getString(id)&&it.isEnabled}?.performClick()==true}
  }

  val ctx=inst.targetContext
  check(ctx.packageName=="dev.emocio.uitest")
  val dir=java.io.File(ctx.noBackupFilesDir,"runtime")
  dir.mkdirs()
  // Prestage the two pristine disk images sparsely in the test package. Runtime verifies the immutable disk.
  for(name in listOf("linux.ext4","terminal.ext4")){
   val file=java.io.File(dir,name)
   if(!file.exists()){
    val temp=java.io.File(dir,"sparse.part")
    java.io.RandomAccessFile(temp,"rw").use { out ->
     out.setLength(0)
     java.util.zip.GZIPInputStream(ctx.assets.open("runtime/"+name+".acimg"),131072).use { input ->
      val block=ByteArray(65536)
      val zeros=ByteArray(65536)
      while(true){
       var n=0
       while(n<block.size){
        val read=input.read(block,n,block.size-n)
        if(read<0)break
        n+=read
       }
       if(n==0)break
       if(n==block.size && block.contentEquals(zeros))out.seek(out.filePointer+n)
       else out.write(block,0,n)
      }
      out.setLength(out.filePointer)
     }
    }
    check(temp.renameTo(file))
   }
  }
  fun boot() {
   tap(R.string.shell_start)
   until("ready"){ LocalRuntime.state.phase==LocalPhase.READY }
  }
  fun stopVm() {
   inst.runOnMainSync{ LocalRuntime.stop(ctx) }
   until("shutdown"){LocalRuntime.state.phase==LocalPhase.STOPPED}
   Thread.sleep(800)
  }
  val sink=StringBuilder()
  val privateOutput=java.util.concurrent.atomic.AtomicBoolean()
  fun command(checkName:String, cmd:String) {
   val tag="AC"+checkName+System.nanoTime()
   inst.runOnMainSync {
    sink.setLength(0)
    TerminalIO.attach({ sink.append(it.decodeToString()) }, {
     privateOutput.set(it.decodeToString() == "synthetic")
    })
    TerminalIO.write(("("+cmd+") && printf '\\n%s%s\\n' "+tag+" OK || printf '\\n%s%s\\n' "+tag+" FAIL\r").toByteArray())
   }
   until(checkName){sink.contains(tag+"OK") || sink.contains(tag+"FAIL")}
   inst.runOnMainSync { check(sink.contains(tag+"OK")) { "Failed "+checkName } }
  }
  try {
   check(LoginProfile.entries.all { ClaudeVault.status(ctx,it)==ClaudeStatus.OFF })
   boot()
   command("CODEX","codex --version | grep -Fq '0.180.0' && codex remote-control --help >/tmp/rc && grep -q start /tmp/rc && grep -q stop /tmp/rc && grep -q pair /tmp/rc")
   command("NOAUTH","! codex login status >/dev/null 2>&1")
   if (InstrumentationRegistry.getArguments().getString("nativeProbe") == "yes") {
    command("PACKAGE", "test -f /run/emocio/codex-package/codex-package.json && bwrap --version && rg --version && test -x /run/emocio/codex-package/bin/codex-code-mode-host")
    command("INITIALIZE", "emocio status codex >/run/init-status 2>&1; grep -qi 'not logged in' /run/init-status")
    val isolated = "su -s /bin/sh accodex -c 'umask 077; export HOME=/run/accodex CODEX_HOME=/run/accodex/.codex PATH=/run/emocio:/usr/local/bin:/usr/bin:/bin; cd /projects/starter; "
    command("SOCKETDIR", isolated+"test \"\$(stat -c %a /run/accodex/.codex)\" = 700 && test -L /run/accodex/.codex/packages/app-server-daemon/current'")
    command("DAEMON", isolated+"codex app-server daemon start >/dev/null 2>&1'")
    command("SOCKET", "python3 -I -S -B -c 'from pathlib import Path; import signal,json,tempfile,re,subprocess; root=Path(\"/run/accodex/.codex\"); assert any(p.is_socket() and (p.parent.stat().st_mode & 0o077)==0 for p in root.rglob(\"*\"))'")
    command("DAEMONSTOP", isolated+"codex app-server daemon stop >/dev/null 2>&1'")
   }
   command("CLAUDE","test -x /usr/local/bin/setup-claude")
   check(LocalRuntime.latestBenchmark != null)
   command("PYTHON","python3 -I -B -c 'import hashlib,tomllib,difflib,unicodedata' && emocio harness --help")
   command("STARTER","emocio where | grep -qx /projects/starter && cd /projects/starter && python3 -B check.py && emocio prepare")
   command("SUPERVISOR","emocio health | grep -q 'claude no managed transport' && ! emocio supervise codex >/run/supervisor-check 2>&1 && grep -q 'login codex' /run/supervisor-check")
   // Synthetic transport exits once, then succeeds. Never invoke a signed-in client.
   command("FAKECLI", "mkdir /run/probe && printf '%s\\n' '#!/bin/sh' 'test \"\$1\" = remote-control || exit 0' 'echo transport >> \"\$HOME/starts\"' 'test \"\$(wc -l < \"\$HOME/starts\")\" -eq 2' > /run/probe/claude && chmod 755 /run/probe/claude")
   command("RECOVERCLI", "su -s /bin/sh acclaude -c 'export PATH=/run/probe:/run/emocio:/usr/bin:/bin HOME=/run/acclaude AC_AGENT=claude; python3 -I -S -B /run/emocio/supervisor.py' && test \"\$(wc -l < /run/acclaude/starts)\" -eq 2")
   command("NODEVICE","! emocio reconnect codex >/run/reconnect-check 2>&1 && grep -q 'login codex' /run/reconnect-check")
   command("DEVTOOLS","emocio dev verify >/run/dev-report && grep -q sample.py /run/dev-report && emocio overview | grep -q freeMiB")
   command("WEBINIT","emocio new site && emocio dev init web --confirm && emocio dev verify && test -s /projects/site/index.html")
   command("LIVEHTML","timeout 6 emocio preview index.html --confirm 2>/dev/null | grep -m1 -q '7717;' && emocio use starter")
   command("PRIVATE","printf syn''thetic >/run/accodex/.pair-ready && echo result")
   until("private pairing frame"){ privateOutput.get() }
   command("HISTORY","test ! -e /run/accodex/.pair-ready")
   inst.runOnMainSync { check(!sink.contains("synthetic")) }
   command("PAIRBLOCK","emocio pair codex >/run/pairwait 2>&1; grep -q 'emocio login codex first' /run/pairwait")
   command("MCP","emocio mcp enable --confirm && emocio mcp probe && emocio mcp disable && ! emocio mcp probe")
   if (InstrumentationRegistry.getArguments().getString("container")=="yes") {
    command("DOCKER","test ! -e /run/docker.sock && emocio container --confirm")
   }
   command("GIT","git --version && emocio new demo && emocio where | grep -q /projects/demo")
   command("EDIT","cd /projects/demo && echo one > note && emocio commit note first && emocio branch trial && echo two > note && emocio commit note second && emocio rollback && grep -qx one note")
   command("WORKTREE","emocio network only github.com && emocio worktree parallel && grep -qx one /projects/parallel/note && emocio use parallel && emocio network | grep -qx github.com:443 && emocio use demo && emocio network default")
   command("ISOLATED","test -x /bin/su && su -s /bin/sh accodex -c 'test -w /projects/demo && test ! -r /run/acclaude' && su -s /bin/sh acclaude -c 'test -w /projects/demo && test ! -r /run/accodex'")
   command("AGENT","emocio status codex >/run/auth-check 2>&1; grep -qi 'not logged in' /run/auth-check")
   command("BLOCKED","emocio remote codex >/run/refused 2>&1; grep -q 'emocio login codex first' /run/refused")
   val fill = android.util.Base64.encodeToString(ByteArray(4096){65}, android.util.Base64.NO_WRAP)
   val contents = (listOf("""["src/test.txt","U3R1ZGlvCg=="]""") +
       (1..80).map { """["src/part$it.txt","$fill"]""" }).joinToString(",", "[", "]").toByteArray()
   val digest = java.security.MessageDigest.getInstance("SHA-256").digest(contents)

   val mock = object : WebEndpoint {
    override fun output(bytes:ByteArray) {}
    override fun close() {}
   }
   inst.runOnMainSync {
    check(TerminalIO.enableWeb(mock))
    for (offset in contents.indices step 12000) {
     val n = minOf(12000, contents.size-offset)
     val upload = java.nio.ByteBuffer.allocate(40+n)
         .put(digest).putInt(contents.size).putInt(offset).put(contents,offset,n).array()
     check(TerminalIO.fromWeb(mock,6,upload))
    }
    TerminalIO.disableWeb()
   }
   until("incoming"){sink.contains("Ready: 81 files")}
   command("IMPORT","emocio inbox && emocio receive import && test -s /projects/import/src/part80.txt && grep -qx Studio /projects/import/src/test.txt")
   stopVm()
   boot()
   command("RESTORE","emocio where | grep -q /projects/import && grep -qx one /projects/demo/note && grep -qx Studio /projects/import/src/test.txt && test ! -e /run/auth-check")
   command("STAGE","echo 'Test only' >/projects/import/AGENTS.md && emocio harness stage /projects/import /run/acproject/stage")
   command("COMPAT","emocio harness compatibility /run/acproject/stage")
   command("PREVIEW","emocio harness import /run/acproject/stage /projects/demo --diff >/run/preview && grep -q 'Test only' /run/preview")
   // Apply only our synthetic instruction file, never a real user's package.
   command("APPLY","approval=\$(python3 -c 'import json;print(json.load(open(\"/run/preview\"))[\"approval\"])') && emocio harness import /run/acproject/stage /projects/demo --apply \"\$approval\"")
   command("READABLE","su -s /bin/sh accodex -c 'grep -q Test /projects/demo/AGENTS.md' && su -s /bin/sh acclaude -c 'grep -q Test /projects/demo/AGENTS.md'")
   val soak = InstrumentationRegistry.getArguments().getString("soakSeconds")?.toInt() ?: 0
   require(soak in 0..86400)
   if (soak > 0) {
    val power = ctx.getSystemService(android.os.PowerManager::class.java)
    fun key(name:String) {
     inst.uiAutomation.executeShellCommand("input keyevent "+name).use { fd ->
      android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).readBytes()
     }
    }
    command("SOAKSTART","echo \$\$ > /run/soak && echo once >> /run/once")
    try {
     key("KEYCODE_SLEEP")
     until("sleep"){ !power.isInteractive }
     val end = android.os.SystemClock.elapsedRealtime() + soak*1000L
     do {
      Thread.sleep(minOf(30000L, maxOf(1L, end-android.os.SystemClock.elapsedRealtime())))
      check(!power.isInteractive && LocalRuntime.state.phase==LocalPhase.READY)
      command("SOAK","grep -qx \$\$ /run/soak && test \$(wc -l </run/once) -eq 1")
     } while(android.os.SystemClock.elapsedRealtime() < end)
    } finally { key("KEYCODE_WAKEUP") }
   }
   if (InstrumentationRegistry.getArguments().getString("existingPackages")=="yes") {
    command("INSTALL","command -v claude >/dev/null || timeout 120 setup-claude >/tmp/packages 2>&1")
    command("REMOTE","claude --version && claude remote-control --help >/tmp/help && grep -qi remote /tmp/help")
    stopVm()
    boot()
    command("PERSIST","git --version && claude --version && test -t 0")
   }
   stopVm()
   // No providers or network tasks run in this boot. Exercise both private ports
   // with test-only records and simulate logout by deleting each file as its owner.
   val fixtures = mapOf(
    LoginProfile.STUDIO_CLAUDE to """{"claudeAiOauth":{"accessToken":"synthetic-claude"}}""",
    LoginProfile.STUDIO_CODEX to """{"auth_mode":"chatgpt","tokens":{"access_token":"synthetic-codex","refresh_token":"fixture","id_token":"fixture"}}"""
   )
   try {
    for ((profile,fixture) in fixtures) {
     check(ClaudeVault.configure(ctx,true,profile))
     check(ClaudeVault.begin(ctx,profile)!!.isEmpty())
     check(ClaudeVault.store(ctx,fixture.toByteArray(),profile))
     check(ClaudeVault.finish(ctx,profile))
    }
    boot()
    command("SHELLPROFILE","test ! -e /run/claude/.credentials.json && test ! -e /run/codex/auth.json")
    for ((profile,fixture) in fixtures) {
     val codex = profile == LoginProfile.STUDIO_CODEX
     val user = if (codex) "accodex" else "acclaude"
     val file = if (codex) "/run/accodex/.codex/auth.json" else "/run/acclaude/.claude/.credentials.json"
     val other = if (codex) "/run/acclaude" else "/run/accodex"
     val hash = java.security.MessageDigest.getInstance("SHA-256").digest(fixture.toByteArray())
      .joinToString("") { "%02x".format(it) }
     command("PRIVATE"+profile.port, "su -s /bin/sh $user -c 'test ! -r $other && sha256sum $file | grep -q ^$hash && rm $file'")
    }
    stopVm()
    for (profile in fixtures.keys) check(ClaudeVault.status(ctx,profile)==ClaudeStatus.EMPTY)
   } finally {
    if (LocalRuntime.state.serviceActive) stopVm()
    for (profile in fixtures.keys) check(ClaudeVault.configure(ctx,false,profile))
   }
   check(LoginProfile.entries.all { ClaudeVault.status(ctx,it)==ClaudeStatus.OFF })
  } finally {
   if(LocalRuntime.state.serviceActive) stopVm()
   inst.runOnMainSync{activity.finish()}
  }
 }
}
