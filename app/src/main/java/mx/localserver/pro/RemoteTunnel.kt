package mx.localserver.pro
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.documentfile.provider.DocumentFile
import okhttp3.*
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.util.concurrent.TimeUnit
class RemoteTunnel(private val context:Context,private val root:DocumentFile){
 companion object { const val URL="https://servidor.franciscoantonioramos.com/remote/"; @Volatile var state="Acceso remoto desactivado" }
 private val prefs=context.getSharedPreferences("server",0)
 private val handler=Handler(Looper.getMainLooper())
 private val client=OkHttpClient.Builder().pingInterval(25,TimeUnit.SECONDS).build()
 private var socket:WebSocket?=null
 private var key=""
 private data class Upload(val file:DocumentFile,val parent:DocumentFile,val name:String,val size:Long,val stream:java.io.OutputStream,var offset:Long=0)
 private var upload:Upload?=null
 @Synchronized private fun abortUpload(){val u=upload;upload=null;if(u!=null){runCatching{u.stream.close()};runCatching{u.file.delete()}}}

 @Volatile private var stopped=false
 private val tick=object:Runnable{override fun run(){if(stopped)return;val token=prefs.getString("remote_token","")!!;if(!prefs.getBoolean("remote",false)||token.length!=64){socket?.cancel();socket=null;state=if(token.length!=64&&prefs.getBoolean("remote",false))"Configura la vinculación" else "Acceso remoto desactivado"}else{if(key!=token){socket?.cancel();socket=null;key=token};if(socket==null)connect(token)};handler.postDelayed(this,3000)}}
 fun start(){handler.post(tick)}
 fun stop(){stopped=true;abortUpload();handler.removeCallbacksAndMessages(null);socket?.cancel();socket=null;state="Desconectado";client.dispatcher.executorService.shutdown();client.connectionPool.evictAll()}
 private fun connect(token:String){state="Conectando...";socket=client.newWebSocket(Request.Builder().url("wss://servidor.franciscoantonioramos.com/tunnel").header("Authorization","Bearer $token").build(),object:WebSocketListener(){
 override fun onMessage(ws:WebSocket,text:String){if(stopped)return;try{val msg=JSONObject(text);if(msg.optString("status")=="connected"){handler.post{if(socket===ws)state="Conectado remotamente"};return};if(msg.optString("id").isNotEmpty())ws.send(answer(msg).toString())}catch(_:Exception){}}
 override fun onFailure(ws:WebSocket,t:Throwable,response:Response?){lost(ws)}
 override fun onClosed(ws:WebSocket,code:Int,reason:String){lost(ws)}
 override fun onClosing(ws:WebSocket,code:Int,reason:String){ws.close(code,null)}
 })}
 private fun lost(ws:WebSocket){abortUpload();handler.post{if(!stopped&&socket===ws){socket=null;state="Reconectando..."}}}
 @Synchronized private fun answer(msg:JSONObject):JSONObject{val out=JSONObject().put("id",msg.getString("id"));try{var node=root;val path=msg.optString("path");for(part in path.split('/').filter{it.isNotEmpty()}){require(!part.startsWith(".")&&!part.contains('\\'));node=node.listFiles().firstOrNull{it.name==part}?:error("No encontrado");if(prefs.contains("path")){val base=File(prefs.getString("path","")!!).canonicalPath;require(File(node.uri.path!!).canonicalPath.startsWith(base+File.separator))}};val op=msg.getString("op");val writable=prefs.getBoolean("remote_write",false);if(op in listOf("upload","upload_begin","upload_chunk","upload_end","mkdir","rename","delete"))require(writable&&prefs.getBoolean("remote",false));fun validName(n:String):String{require(n.isNotBlank()&&n.length<=200&&!n.startsWith(".")&&!n.contains('/')&&!n.contains('\\')&&!n.any{it.isISOControl()});return n};when(op){"upload_abort"->{abortUpload()};"upload_begin"->{abortUpload();require(node.isDirectory);val name=validName(msg.getString("name"));val size=msg.getLong("size");require(size>=0&&node.findFile(name)==null);val temp=".lsp-"+java.util.UUID.randomUUID().toString()+".part";val f=node.createFile("application/octet-stream",temp)?:error("No se pudo crear");try{require(f.name==temp);upload=Upload(f,node,name,size,context.contentResolver.openOutputStream(f.uri,"w")?:error("Sin escritura"))}catch(e:Exception){f.delete();throw e}};"upload_chunk"->{val u=upload?:error("Sin subida");val bytes=Base64.decode(msg.getString("data"),Base64.DEFAULT);require(msg.getLong("offset")==u.offset&&bytes.size in 1..262144&&bytes.size.toLong()<=u.size-u.offset);u.stream.write(bytes);u.offset+=bytes.size};"upload_end"->{val u=upload?:error("Sin subida");require(u.offset==u.size&&u.parent.findFile(u.name)==null);u.stream.close();require(u.file.renameTo(u.name));upload=null};"upload"->{require(node.isDirectory);val name=validName(msg.getString("name"));require(node.findFile(name)==null);val bytes=Base64.decode(msg.getString("data"),Base64.DEFAULT);require(bytes.size<=8388608);val f=node.createFile("application/octet-stream",name)?:error("No se pudo crear");try{require(f.name==name);context.contentResolver.openOutputStream(f.uri,"w")!!.use{it.write(bytes)}}catch(e:Exception){f.delete();throw e}};"mkdir"->{require(node.isDirectory);val name=validName(msg.getString("name"));require(node.findFile(name)==null);require(node.createDirectory(name)!=null)};"rename"->{require(path.isNotEmpty());val name=validName(msg.getString("name"));val parent=node.parentFile?:error("Sin padre");require(parent.findFile(name)==null);require(node.renameTo(name))};"delete"->{require(path.isNotEmpty());require(!node.isDirectory||node.listFiles().isEmpty());require(node.delete())};"list"->{require(node.isDirectory);val arr=JSONArray();node.listFiles().filter{it.name?.startsWith(".")==false}.take(2000).forEach{arr.put(JSONObject().put("name",it.name).put("dir",it.isDirectory).put("size",it.length()))};out.put("items",arr).put("writable",writable)};"stat"->{require(node.isFile);out.put("name",node.name).put("size",node.length())};"chunk"->{require(node.isFile);val offset=msg.getLong("offset");val count=msg.getInt("count");require(offset>=0&&count in 1..262144);val data=context.contentResolver.openInputStream(node.uri)!!.use{src->var left=offset;while(left>0){val n=src.skip(left);if(n>0)left-=n else {require(src.read()!=-1);left--}};val buf=ByteArray(count);var used=0;while(used<count){val n=src.read(buf,used,count-used);if(n<=0)break;used+=n};buf.copyOf(used)};out.put("data",Base64.encodeToString(data,Base64.NO_WRAP))};"download"->{require(node.isFile&&node.length()<=8388608);val data=context.contentResolver.openInputStream(node.uri)!!.use{src->val b=java.io.ByteArrayOutputStream();val buf=ByteArray(32768);while(true){val n=src.read(buf);if(n<0)break;require(b.size()+n<=8388608);b.write(buf,0,n)};b.toByteArray()};out.put("data",Base64.encodeToString(data,Base64.NO_WRAP)).put("name",node.name)};else->error("Operación inválida")};out.put("ok",true)}catch(_:Exception){if(msg.optString("op").startsWith("upload_"))abortUpload();out.put("ok",false).put("error","Operación rechazada o archivo no disponible")};return out}
}
