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
   repeat(320){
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
  fun command(checkName:String, cmd:String) {
   val tag="AC"+checkName+System.nanoTime()
   inst.runOnMainSync {
    sink.setLength(0)
    TerminalIO.attach { sink.append(it.decodeToString()) }
    TerminalIO.write(("("+cmd+") && printf '\\n%s%s\\n' "+tag+" OK || printf '\\n%s%s\\n' "+tag+" FAIL\r").toByteArray())
   }
   until(checkName){sink.contains(tag+"OK") || sink.contains(tag+"FAIL")}
   inst.runOnMainSync { check(sink.contains(tag+"OK")) { "Failed "+checkName } }
  }
  try {
   check(ClaudeVault.status(ctx)==ClaudeStatus.OFF)
   boot()
   command("CODEX","codex --version | grep -Fq '0.180.0' && codex remote-control --help >/tmp/rc && grep -q start /tmp/rc && grep -q stop /tmp/rc && grep -q pair /tmp/rc")
   command("NOAUTH","! codex login status >/dev/null 2>&1")
   command("CLAUDE","test -x /usr/local/bin/setup-claude")
   check(LocalRuntime.latestBenchmark != null)
   command("PYTHON","python3 -I -B -c 'import hashlib,tomllib,difflib,unicodedata' && emocio harness --help")
   command("GIT","git --version && emocio new demo && emocio where | grep -q /projects/demo")
   command("EDIT","cd /projects/demo && echo one > note && emocio commit note first && emocio branch trial && echo two > note && emocio commit note second && emocio rollback && grep -qx one note")
   command("WORKTREE","emocio network only github.com && emocio worktree parallel && grep -qx one /projects/parallel/note && emocio use parallel && emocio network | grep -qx github.com:443 && emocio use demo && emocio network default")
   command("ISOLATED","test -x /bin/su && su -s /bin/sh accodex -c 'test -w /projects/demo && test ! -r /run/acclaude' && su -s /bin/sh acclaude -c 'test -w /projects/demo && test ! -r /run/accodex'")
   command("AGENT","emocio status codex >/run/auth-check 2>&1; grep -qi 'not logged in' /run/auth-check")
   command("BLOCKED","emocio remote codex >/run/refused 2>&1; grep -q 'emocio login codex first' /run/refused")
   val contents = """[["src/test.txt","U3R1ZGlvCg=="]]""".toByteArray()
   val digest = java.security.MessageDigest.getInstance("SHA-256").digest(contents)
   val upload = java.nio.ByteBuffer.allocate(40+contents.size)
       .put(digest).putInt(contents.size).putInt(0).put(contents).array()
   val mock = object : WebEndpoint {
    override fun output(bytes:ByteArray) {}
    override fun close() {}
   }
   inst.runOnMainSync {
    check(TerminalIO.enableWeb(mock))
    check(TerminalIO.fromWeb(mock,6,upload))
    TerminalIO.disableWeb()
   }
   until("incoming"){sink.contains("Ready: 1 files")}
   command("IMPORT","emocio inbox && emocio receive import && grep -qx Studio /projects/import/src/test.txt")
   stopVm()
   boot()
   command("RESTORE","emocio where | grep -q /projects/import && grep -qx one /projects/demo/note && grep -qx Studio /projects/import/src/test.txt && test ! -e /run/auth-check")
   command("STAGE","echo 'Test only' >/projects/import/AGENTS.md && emocio harness stage /projects/import /run/acproject/stage")
   command("PREVIEW","emocio harness import /run/acproject/stage /projects/demo --diff >/run/preview && grep -q 'Test only' /run/preview")
   // Apply only our synthetic instruction file, never a real user's package.
   command("APPLY","approval=\$(python3 -c 'import json;print(json.load(open(\"/run/preview\"))[\"approval\"])') && emocio harness import /run/acproject/stage /projects/demo --apply \"\$approval\"")
   command("READABLE","su -s /bin/sh accodex -c 'grep -q Test /projects/demo/AGENTS.md' && su -s /bin/sh acclaude -c 'grep -q Test /projects/demo/AGENTS.md'")
   if (InstrumentationRegistry.getArguments().getString("existingPackages")=="yes") {
    command("INSTALL","command -v claude >/dev/null || timeout 120 setup-claude >/tmp/packages 2>&1")
    command("REMOTE","claude --version && claude remote-control --help >/tmp/help && grep -qi remote /tmp/help")
    stopVm()
    boot()
    command("PERSIST","git --version && claude --version && test -t 0")
   }
  } finally {
   if(LocalRuntime.state.serviceActive) stopVm()
   inst.runOnMainSync{activity.finish()}
  }
 }
}
