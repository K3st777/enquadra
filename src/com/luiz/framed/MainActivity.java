package com.luiz.framed;
import android.Manifest;import android.app.*;import android.content.*;import android.content.pm.PackageManager;
import android.graphics.*;import android.hardware.camera2.*;import android.media.*;
import android.net.Uri;import android.os.*;import android.provider.MediaStore;import android.util.*;
import android.view.*;import android.widget.*;
import org.json.*;import java.io.*;import java.net.*;import java.nio.ByteBuffer;import java.util.*;

public class MainActivity extends Activity {
 TextureView preview; Overlay overlay; TextView dica; Button scanBtn;
 CameraDevice camera; CameraCaptureSession session; HandlerThread thread; Handler bg;
 Size previewSize, jpegSize; int sensorOrientation=90, filter=0;
 String[] filterNames={"Original","CINE","DUSK"};
 SharedPreferences prefs; ImageReader imageReader; CaptureRequest.Builder previewReq;
 SceneFrameTracker tracker;

 static class Overlay extends View{
  float x=-1,y,w,h; RectF img=new RectF(); Paint grid=new Paint(),box=new Paint();
  Overlay(Context c){super(c);grid.setColor(0x66FFFFFF);grid.setStrokeWidth(2);
   box.setColor(Color.YELLOW);box.setStyle(Paint.Style.STROKE);box.setStrokeWidth(8);}
  protected void onDraw(Canvas cv){super.onDraw(cv);
   if(img.isEmpty())img.set(0,0,getWidth(),getHeight());
   for(int i=1;i<3;i++){
    cv.drawLine(img.left+img.width()*i/3f,img.top,img.left+img.width()*i/3f,img.bottom,grid);
    cv.drawLine(img.left,img.top+img.height()*i/3f,img.right,img.top+img.height()*i/3f,grid);}
   if(x>=0){cv.save();cv.clipRect(img);
     cv.drawRect(img.left+x*img.width(),img.top+y*img.height(),
     img.left+(x+w)*img.width(),img.top+(y+h)*img.height(),box);cv.restore();}}
 }

 public void onCreate(Bundle b){super.onCreate(b);prefs=getSharedPreferences("framed",MODE_PRIVATE);
  FrameLayout root=new FrameLayout(this);root.setBackgroundColor(Color.BLACK);
  preview=new TextureView(this);root.addView(preview,new FrameLayout.LayoutParams(-1,-1));
  overlay=new Overlay(this);root.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
  dica=new TextView(this);dica.setText("Aponte para a cena e toque em Scan");dica.setTextColor(Color.WHITE);
  dica.setBackgroundColor(0xAA000000);dica.setPadding(24,16,24,16);dica.setTextSize(16);
  FrameLayout.LayoutParams dl=new FrameLayout.LayoutParams(-1,-2);dl.topMargin=40;root.addView(dica,dl);
  LinearLayout bar=new LinearLayout(this);bar.setOrientation(LinearLayout.HORIZONTAL);bar.setGravity(Gravity.CENTER);
  bar.setBackgroundColor(0xAA000000);bar.setPadding(8,12,8,12);
  scanBtn=btn(bar,"Scan");Button photo=btn(bar,"Foto");Button filt=btn(bar,"Original");
  Button clear=btn(bar,"Limpar");Button gear=btn(bar,"⚙");
  FrameLayout.LayoutParams bl=new FrameLayout.LayoutParams(-1,-2);bl.gravity=Gravity.BOTTOM;root.addView(bar,bl);
  setContentView(root);
  tracker=new SceneFrameTracker(preview,overlay,
   ()->displayRect(preview.getWidth(),preview.getHeight()),
   new SceneFrameTracker.Callback(){
    public void onUpdate(RectF r){overlay.x=r.left;overlay.y=r.top;
     overlay.w=r.width();overlay.h=r.height();overlay.invalidate();}
    public void onTrackingLost(String motivo){overlay.x=-1;overlay.invalidate();
     dica.setText(motivo);}});
  scanBtn.setOnClickListener(v->scan());
  photo.setOnClickListener(v->takePhoto());
  filt.setOnClickListener(v->{filter=(filter+1)%3;filt.setText(filterNames[filter]);applyLiveFilter();
   toast("Filtro ao vivo: "+filterNames[filter]);});
  clear.setOnClickListener(v->{tracker.stop();overlay.x=-1;overlay.invalidate();dica.setText("Moldura limpa. Toque em Scan de novo.");});
  gear.setOnClickListener(v->keyDialog());
  preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener(){
   public void onSurfaceTextureAvailable(SurfaceTexture s,int w,int h){configureTransform(w,h);startCamera();}
   public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){configureTransform(w,h);}
   public boolean onSurfaceTextureDestroyed(SurfaceTexture s){closeCamera();return true;}
   public void onSurfaceTextureUpdated(SurfaceTexture s){}});
  if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
   requestPermissions(new String[]{Manifest.permission.CAMERA},1);
 }
 Button btn(LinearLayout bar,String t){Button b=new Button(this);b.setText(t);
  b.setSingleLine(true);b.setTextSize(12);b.setPadding(4,8,4,8);
  bar.addView(b,new LinearLayout.LayoutParams(0,-2,1));return b;}
 void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}

 public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);
  if(g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)startCamera();
  else dica.setText("Permissão de câmera negada.");}

 // Retângulo onde a imagem 4:3 aparece na tela (fit-center, sem esticar nem cortar).
 // É a referência única: transform do preview, grade, moldura do Scan e crop do frame.
 RectF displayRect(int viewW,int viewH){
  if(previewSize==null||viewW==0||viewH==0)return new RectF(0,0,viewW,viewH);
  float imgAspect=(float)previewSize.getHeight()/previewSize.getWidth(); // retrato: 3:4
  float viewAspect=(float)viewW/viewH, w, h;
  if(viewAspect>imgAspect){h=viewH;w=h*imgAspect;}else{w=viewW;h=w/imgAspect;}
  float l=(viewW-w)/2f,t=(viewH-h)/2f;
  return new RectF(l,t,l+w,t+h);
 }
 void configureTransform(int viewW,int viewH){
  if(previewSize==null||viewW==0||viewH==0)return;
  RectF r=displayRect(viewW,viewH);
  Matrix m=new Matrix();
  // TextureView desenha o buffer preenchendo a view; escala pra caber (fit-center) e centraliza.
  m.setScale(r.width()/viewW,r.height()/viewH,viewW/2f,viewH/2f);
  preview.setTransform(m);
  overlay.img.set(r);overlay.invalidate();
 }

 void applyLiveFilter(){
  if(Build.VERSION.SDK_INT>=31){
   preview.setRenderEffect(filter==0?null:
    RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(filterMatrix())));
  }else{
   Paint p=new Paint();
   if(filter!=0)p.setColorFilter(new ColorMatrixColorFilter(filterMatrix()));
   preview.setLayerPaint(p);
  }
 }

 void startCamera(){
  if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED
     ||!preview.isAvailable()||camera!=null)return;
  thread=new HandlerThread("cam");thread.start();bg=new Handler(thread.getLooper());
  try{CameraManager cm=(CameraManager)getSystemService(CAMERA_SERVICE);String id=null;
   CameraCharacteristics chars=null;
   for(String cid:cm.getCameraIdList()){
    CameraCharacteristics c=cm.getCameraCharacteristics(cid);
    Integer f=c.get(CameraCharacteristics.LENS_FACING);
    if(f!=null&&f==CameraCharacteristics.LENS_FACING_BACK){id=cid;chars=c;break;}}
   if(id==null){id=cm.getCameraIdList()[0];chars=cm.getCameraCharacteristics(id);}
   Integer so=chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
   if(so!=null)sensorOrientation=so;
   android.hardware.camera2.params.StreamConfigurationMap map=
    chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
   // Preview 4:3 (sensor é paisagem: largura>altura), maior até 1920 de largura.
   previewSize=null;
   for(Size s:map.getOutputSizes(SurfaceTexture.class))
    if(s.getWidth()*3==s.getHeight()*4&&s.getWidth()<=1920
       &&(previewSize==null||s.getWidth()>previewSize.getWidth()))previewSize=s;
   if(previewSize==null)previewSize=map.getOutputSizes(SurfaceTexture.class)[0];
   // JPEG 4:3 até 12 MP, o maior disponível.
   jpegSize=null;
   for(Size s:map.getOutputSizes(ImageFormat.JPEG))
    if(s.getWidth()*3==s.getHeight()*4&&(long)s.getWidth()*s.getHeight()<=12_000_000L
       &&(jpegSize==null||s.getWidth()>jpegSize.getWidth()))jpegSize=s;
   if(jpegSize==null)jpegSize=map.getOutputSizes(ImageFormat.JPEG)[0];
   imageReader=ImageReader.newInstance(jpegSize.getWidth(),jpegSize.getHeight(),ImageFormat.JPEG,2);
   imageReader.setOnImageAvailableListener(reader->{
    try(Image img=reader.acquireLatestImage()){
     if(img==null)return;
     ByteBuffer buf=img.getPlanes()[0].getBuffer();
     byte[] bytes=new byte[buf.remaining()];buf.get(bytes);
     saveJpeg(bytes);
    }catch(Exception e){runOnUiThread(()->toast("Erro ao salvar: "+e.getMessage()));}
   },bg);
   runOnUiThread(()->configureTransform(preview.getWidth(),preview.getHeight()));
   cm.openCamera(id,new CameraDevice.StateCallback(){
    public void onOpened(CameraDevice c){camera=c;createSession();}
    public void onDisconnected(CameraDevice c){c.close();camera=null;}
    public void onError(CameraDevice c,int e){c.close();camera=null;
     runOnUiThread(()->dica.setText("Erro ao abrir câmera: "+e));}
   },bg);
  }catch(Exception e){dica.setText("Erro câmera: "+e.getMessage());}
 }
 void createSession(){try{
   SurfaceTexture st=preview.getSurfaceTexture();
   st.setDefaultBufferSize(previewSize.getWidth(),previewSize.getHeight());
   Surface surf=new Surface(st);
   previewReq=camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
   previewReq.addTarget(surf);
   previewReq.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
   camera.createCaptureSession(Arrays.asList(surf,imageReader.getSurface()),
    new CameraCaptureSession.StateCallback(){
     public void onConfigured(CameraCaptureSession s){session=s;
      try{s.setRepeatingRequest(previewReq.build(),null,bg);}catch(Exception e){}}
     public void onConfigureFailed(CameraCaptureSession s){
      runOnUiThread(()->dica.setText("Falha ao configurar preview."));}
    },bg);
  }catch(Exception e){runOnUiThread(()->dica.setText("Erro preview: "+e.getMessage()));}}
 void closeCamera(){try{if(session!=null)session.close();if(camera!=null)camera.close();
   if(imageReader!=null)imageReader.close();}catch(Exception e){}
  session=null;camera=null;imageReader=null;if(thread!=null)thread.quitSafely();}
 protected void onPause(){super.onPause();if(tracker!=null)tracker.stop();closeCamera();}
 protected void onResume(){super.onResume();if(preview!=null&&preview.isAvailable())startCamera();}

 int jpegOrientation(){
  int rot=getWindowManager().getDefaultDisplay().getRotation();
  int degrees=rot==Surface.ROTATION_90?90:rot==Surface.ROTATION_180?180:rot==Surface.ROTATION_270?270:0;
  return (sensorOrientation-degrees+360)%360;
 }
 void takePhoto(){
  if(camera==null||session==null){toast("Câmera ainda não pronta.");return;}
  try{
   CaptureRequest.Builder req=camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
   req.addTarget(imageReader.getSurface());
   req.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
   req.set(CaptureRequest.JPEG_ORIENTATION,jpegOrientation());
   req.set(CaptureRequest.JPEG_QUALITY,(byte)95);
   session.capture(req.build(),null,bg);
   toast("Capturando em "+jpegSize.getWidth()+"x"+jpegSize.getHeight()+"...");
  }catch(Exception e){toast("Erro ao capturar: "+e.getMessage());}
 }
 void saveJpeg(byte[] bytes){
  try{
   byte[] out=bytes;
   if(filter!=0){
    // Decodifica, gira conforme EXIF, aplica a mesma ColorMatrix do preview e recomprime.
    int rotation=0;
    try{ExifInterface ex=new ExifInterface(new ByteArrayInputStream(bytes));
     int o=ex.getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);
     if(o==ExifInterface.ORIENTATION_ROTATE_90)rotation=90;
     else if(o==ExifInterface.ORIENTATION_ROTATE_180)rotation=180;
     else if(o==ExifInterface.ORIENTATION_ROTATE_270)rotation=270;
    }catch(Exception ignored){}
    Bitmap src=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
    if(rotation!=0){Matrix m=new Matrix();m.postRotate(rotation);
     Bitmap r=Bitmap.createBitmap(src,0,0,src.getWidth(),src.getHeight(),m,true);
     if(r!=src)src.recycle();src=r;}
    Bitmap dst=Bitmap.createBitmap(src.getWidth(),src.getHeight(),Bitmap.Config.ARGB_8888);
    Canvas cv=new Canvas(dst);Paint p=new Paint();
    p.setColorFilter(new ColorMatrixColorFilter(filterMatrix()));
    cv.drawBitmap(src,0,0,p);src.recycle();
    ByteArrayOutputStream baos=new ByteArrayOutputStream();
    dst.compress(Bitmap.CompressFormat.JPEG,92,baos);dst.recycle();
    out=baos.toByteArray();
   }
   ContentValues v=new ContentValues();
   v.put(MediaStore.Images.Media.DISPLAY_NAME,"framed_"+System.currentTimeMillis()+".jpg");
   v.put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
   v.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FramedClone");
   Uri uri=getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,v);
   try(OutputStream os=getContentResolver().openOutputStream(uri)){os.write(out);}
   runOnUiThread(()->toast("Foto salva na galeria (Pictures/FramedClone) com filtro "+filterNames[filter]));
  }catch(Exception e){runOnUiThread(()->toast("Erro ao salvar: "+e.getMessage()));}
 }

 void keyDialog(){EditText et=new EditText(this);et.setHint("Chave da API do Gemini (AI Studio)");
  et.setText(prefs.getString("key",""));et.setInputType(0x00000081);
  new AlertDialog.Builder(this).setTitle("Chave do Gemini").setView(et)
   .setMessage("Pegue grátis em aistudio.google.com. Fica salva só neste aparelho.")
   .setPositiveButton("Salvar",(d,w)->{prefs.edit().putString("key",et.getText().toString().trim()).apply();
    toast("Chave salva.");})
   .setNegativeButton("Cancelar",null).show();}

 // Frame limpo (sem filtro ao vivo), recortado na área da imagem — coordenadas do
 // Scan batem com o retângulo desenhado no overlay.
 Bitmap frameBitmap(int maxW){
  Bitmap b=preview.getBitmap();if(b==null)return null;
  RectF r=displayRect(preview.getWidth(),preview.getHeight());
  float sx=(float)b.getWidth()/preview.getWidth(),sy=(float)b.getHeight()/preview.getHeight();
  int l=Math.max(0,Math.round(r.left*sx)),t=Math.max(0,Math.round(r.top*sy));
  int w=Math.min(b.getWidth()-l,Math.round(r.width()*sx));
  int h=Math.min(b.getHeight()-t,Math.round(r.height()*sy));
  if(w>0&&h>0&&(l>0||t>0||w<b.getWidth()||h<b.getHeight()))
   b=Bitmap.createBitmap(b,l,t,w,h);
  if(b.getWidth()>maxW){int nh=b.getHeight()*maxW/b.getWidth();
   b=Bitmap.createScaledBitmap(b,maxW,nh,true);}
  return b;
 }

 void scan(){String key=prefs.getString("key","");
  if(key.isEmpty()){dica.setText("Sem chave do Gemini. Toque na engrenagem ⚙ e cole sua chave.");
   keyDialog();return;}
  tracker.stop();
  Bitmap bmp=frameBitmap(768);if(bmp==null){dica.setText("Preview ainda não pronto.");return;}
  Bitmap snapshot=bmp; // referência do rastreamento: frame do clique, antes da rede
  scanBtn.setEnabled(false);dica.setText("Analisando a cena com o Gemini...");
  new Thread(()->{try{
    ByteArrayOutputStream baos=new ByteArrayOutputStream();
    bmp.compress(Bitmap.CompressFormat.JPEG,80,baos);
    String b64=android.util.Base64.encodeToString(baos.toByteArray(),android.util.Base64.NO_WRAP);
    String prompt="Você é um coach de fotografia. Analise a imagem e encontre o melhor enquadramento fotográfico dentro dela (regra dos terços, sujeito, luz). Responda SOMENTE com JSON válido, sem markdown, neste formato: {\"x\":0.0,\"y\":0.0,\"w\":0.5,\"h\":0.5,\"dica\":\"texto curto em pt-BR dizendo como se mover/enquadrar\"}. x,y é o canto superior esquerdo do retângulo e w,h largura/altura, tudo fração 0 a 1 da imagem.";
    JSONObject part1=new JSONObject().put("text",prompt);
    JSONObject inline=new JSONObject().put("mime_type","image/jpeg").put("data",b64);
    JSONObject part2=new JSONObject().put("inline_data",inline);
    JSONObject content=new JSONObject().put("parts",new JSONArray().put(part1).put(part2));
    JSONObject body=new JSONObject().put("contents",new JSONArray().put(content));
    URL url=new URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent");
    HttpURLConnection con=(HttpURLConnection)url.openConnection();
    con.setRequestMethod("POST");con.setConnectTimeout(20000);con.setReadTimeout(60000);
    con.setRequestProperty("Content-Type","application/json");
    con.setRequestProperty("x-goog-api-key",key);
    con.setDoOutput(true);con.getOutputStream().write(body.toString().getBytes("UTF-8"));
    int code=con.getResponseCode();
    InputStream in=code<300?con.getInputStream():con.getErrorStream();
    String resp=readAll(in);
    if(code>=300)throw new Exception("HTTP "+code+": "+resp.substring(0,Math.min(300,resp.length())));
    JSONObject r=new JSONObject(resp);
    String text=r.getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
      .getJSONArray("parts").getJSONObject(0).getString("text");
    text=text.replaceAll("(?s)```json|```","").trim();
    int a=text.indexOf('{'),z=text.lastIndexOf('}');
    if(a<0||z<0)throw new Exception("Resposta sem JSON: "+text);
    JSONObject j=new JSONObject(text.substring(a,z+1));
    float x=(float)j.getDouble("x"),y=(float)j.getDouble("y"),
          w=(float)j.getDouble("w"),h=(float)j.getDouble("h");
    String tip=j.optString("dica","Enquadre dentro do retângulo amarelo.");
    float cx=clamp(x),cy=clamp(y);
    float cw=Math.min(clamp(w),1f-cx),ch=Math.min(clamp(h),1f-cy);
    runOnUiThread(()->{overlay.x=cx;overlay.y=cy;overlay.w=cw;overlay.h=ch;
     overlay.invalidate();dica.setText(tip);scanBtn.setEnabled(true);
     tracker.start(snapshot,new RectF(cx,cy,cx+cw,cy+ch));});
   }catch(Exception e){runOnUiThread(()->{
    dica.setText("Erro no scan: "+e.getMessage());scanBtn.setEnabled(true);});}
  }).start();}
 float clamp(float v){return Math.max(0f,Math.min(1f,v));}
 String readAll(InputStream in)throws Exception{ByteArrayOutputStream o=new ByteArrayOutputStream();
  byte[] buf=new byte[8192];int n;while((n=in.read(buf))>0)o.write(buf,0,n);
  return o.toString("UTF-8");}

 ColorMatrix filterMatrix(){
  if(filter==1)return new ColorMatrix(new float[]{
   1.15f,0,0,0,-18, 0,1.08f,0,0,-8, 0,0,1.2f,0,6, 0,0,0,1,0}); // CINE
  if(filter==2)return new ColorMatrix(new float[]{
   1.05f,0.08f,0,0,14, 0.04f,0.98f,0,0,8, 0,0,0.82f,0,18, 0,0,0,1,0}); // DUSK
  return new ColorMatrix();}
}
