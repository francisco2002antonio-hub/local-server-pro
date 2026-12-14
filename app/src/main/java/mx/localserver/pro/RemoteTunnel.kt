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
 @Volatile private var stopped=false
 private val tick=object:Runnable{override fun run(){if(stopped)return;val token=prefs.getString("remote_token","")!!;if(!prefs.getBoolean("remote",false)||token.length!=64){socket?.cancel();socket=null;state=if(token.length!=64&&prefs.getBoolean("remote",false))"Configura la vinculación" else "Acceso remoto desactivado"}else{if(key!=token){socket?.cancel();socket=null;key=token};if(socket==null)connect(token)};handler.postDelayed(this,3000)}}
 fun start(){handler.post(tick)}
 fun stop(){stopped=true;handler.removeCallbacksAndMessages(null);socket?.cancel();socket=null;state="Desconectado";client.dispatcher.executorService.shutdown();client.connectionPool.evictAll()}
 private fun connect(token:String){state="Conectando...";socket=client.newWebSocket(Request.Builder().url("wss://servidor.franciscoantonioramos.com/tunnel").header("Authorization","Bearer $token").build(),object:WebSocketListener(){
 override fun onMessage(ws:WebSocket,text:String){if(stopped)return;try{val msg=JSONObject(text);if(msg.optString("status")=="connected"){handler.post{if(socket===ws)state="Conectado remotamente"};return};if(msg.optString("id").isNotEmpty())ws.send(answer(msg).toString())}catch(_:Exception){}}
 override fun onFailure(ws:WebSocket,t:Throwable,response:Response?){lost(ws)}
 override fun onClosed(ws:WebSocket,code:Int,reason:String){lost(ws)}
 override fun onClosing(ws:WebSocket,code:Int,reason:String){ws.close(code,null)}
 })}
 private fun lost(ws:WebSocket){handler.post{if(!stopped&&socket===ws){socket=null;state="Reconectando..."}}}
 private fun answer(msg:JSONObject):JSONObject{val out=JSONObject().put("id",msg.getString("id"));try{var node=root;val path=msg.optString("path");for(part in path.split('/').filter{it.isNotEmpty()}){require(!part.startsWith(".")&&!part.contains('\\'));node=node.listFiles().firstOrNull{it.name==part}?:error("No encontrado");if(prefs.contains("path")){val base=File(prefs.getString("path","")!!).canonicalPath;require(File(node.uri.path!!).canonicalPath.startsWith(base+File.separator))}};when(msg.getString("op")){"list"->{require(node.isDirectory);val arr=JSONArray();node.listFiles().filter{it.name?.startsWith(".")==false}.take(2000).forEach{arr.put(JSONObject().put("name",it.name).put("dir",it.isDirectory).put("size",it.length()))};out.put("items",arr)};"download"->{require(node.isFile&&node.length()<=8388608);val data=context.contentResolver.openInputStream(node.uri)!!.use{src->val b=java.io.ByteArrayOutputStream();val buf=ByteArray(32768);while(true){val n=src.read(buf);if(n<0)break;require(b.size()+n<=8388608);b.write(buf,0,n)};b.toByteArray()};out.put("data",Base64.encodeToString(data,Base64.NO_WRAP)).put("name",node.name)};else->error("Operación inválida")};out.put("ok",true)}catch(_:Exception){out.put("ok",false).put("error","Archivo no disponible o supera 8 MiB")};return out}
}
