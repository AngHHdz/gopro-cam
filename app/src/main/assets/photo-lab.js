(() => {
  const $ = id => document.getElementById(id);
  if ($('sdLab')) return;
  const style = document.createElement('style');
  style.textContent = `
    #sdLab{margin:14px 0;padding:14px;border:1px solid var(--line);border-radius:12px;text-align:left}
    #sdGrid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px;margin:10px 0}
    #sdGrid button{padding:4px;min-width:0}
    #sdGrid img{width:100%;aspect-ratio:1;object-fit:cover;border-radius:7px;display:block}
    #sdPreview,#sdResult{width:100%;max-height:55vh;object-fit:contain;background:#07121a;border-radius:8px;margin-top:8px}
    #sdActions{display:flex;flex-wrap:wrap;gap:6px;margin-top:8px}
    #sdLab button:disabled{opacity:.45}
    .sdMuted{font-size:12px;color:#a9bdc7;line-height:1.45}
    #sdStrength{width:100%;margin:8px 0}
    #sdProgress{width:100%;height:9px;margin:8px 0;accent-color:#19b7d2}
    #sdProgress[hidden]{display:none}#sdDownload:disabled{opacity:.8;cursor:wait}#sdProgressText{min-height:18px;font-weight:600}
    #sdProgressText{font-size:12px;color:#a9bdc7;margin:0 0 8px}
    #sdAiFeedback{margin:10px 0;padding:10px;border:1px solid var(--line);border-radius:8px;background:rgba(255,255,255,.025)}
    #sdAiFeedback p{margin:6px 0}
    #sdSaveOriginal{border-color:var(--go)}
    #sdAiModes{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin:12px 0}
    #sdAiModes button[aria-pressed="true"]{background:var(--go);color:#06151c;border-color:var(--go)}
    #sdCloudNotice{padding:9px;border-left:3px solid #d9a441;background:rgba(217,164,65,.08)}
    #sdCloud:disabled{opacity:.45}
  `;
  document.head.append(style);
  const anchor = $('see')?.parentElement || $('modes');
  if (!anchor) return;
  const panel = document.createElement('section');
  panel.id = 'sdLab';
  panel.innerHTML = `
    <button id="sdToggle" type="button">▣ Galería de tarjeta SD</button>
    <div id="sdContent" hidden>
      <p class="sdMuted" id="sdStatus">Conecta la GoPro para consultar su tarjeta SD.</p>
      <button id="sdReload" type="button">Actualizar galería</button>
      <div id="sdGrid"></div>
      <p id="sdSelected" class="sdMuted">Selecciona una fotografía.</p>
      <img id="sdPreview" hidden alt="Fotografía original">
      <div id="sdAiModes" role="group" aria-label="Motor de mejora">
        <button id="sdModeLocal" type="button" aria-pressed="true">IA local</button>
        <button id="sdModeCloud" type="button" aria-pressed="false">IA en nube</button>
      </div>
      <div id="sdCloudNotice" hidden>
        <p class="sdMuted">La fotografía se enviará a Hugging Face para procesarla con Retinexformer. El servicio gratuito tiene colas y límites variables. No uses este modo con fotos privadas.</p>
        <label class="sdMuted"><input id="sdCloudConsent" type="checkbox"> Autorizo enviar esta fotografía a Hugging Face para procesarla.</label>
      </div>
      <div id="sdActions">
        <button id="sdQuick" type="button" disabled>Mejora rápida</button>
        <button id="sdAi" type="button" disabled>Mejorar local</button>
        <button id="sdCloud" type="button" disabled hidden>Mejorar en nube</button>
        <button id="sdSave" type="button" disabled>Guardar mejorada</button>
        <button id="sdReset" type="button" disabled>Ver original</button>
        <button id="sdSaveOriginal" type="button" disabled>Guardar original</button>
      </div>
      <label class="sdMuted" for="sdStrength">Intensidad de IA: <span id="sdStrengthValue">60%</span></label>
      <input id="sdStrength" type="range" min="25" max="70" step="5" value="60">
      <div id="sdAiFeedback">
        <progress id="sdProgress" max="100" value="0" hidden></progress>
        <p id="sdProgressText" class="sdMuted" hidden></p>
        <p class="sdMuted" id="sdAiStatus">NAFNet: modelo no descargado. Descarga inicial de 117 MB; no requiere conexión con la cámara. Las fotografías nunca se envían a Internet.</p>
      </div>
      <label class="sdMuted"><input id="sdDocumentMode" type="checkbox"> Modo Documento (sin cambios de color; conserva original y SHA-256)</label>
      <label class="sdMuted"><input id="sdFisheye" type="checkbox"> Corregir ojo de pez (experimental)</label>
      <button id="sdDownload" type="button">Descargar modelo NAFNet (117 MB)</button>
      <p class="sdMuted">La descarga necesita Internet, pero no requiere estar conectado a la GoPro. Si estás en el Wi-Fi de la cámara, la app intentará usar datos móviles sin desconectarla. Si se interrumpe, podrás reanudarla.</p>
      <img id="sdResult" hidden alt="Fotografía mejorada">
      <p class="sdMuted">NAFNet reduce ruido con IA local. Después aplica una curva tonal suave para levantar sombras y proteger luces. No genera ni sustituye objetos. El original de la SD permanece intacto.</p>
    </div>`;
  anchor.after(panel);

  const status=$('sdStatus'), grid=$('sdGrid'), preview=$('sdPreview'), result=$('sdResult');
  let selected=null, sourceImage=null, sourceBlob=null, processedCanvas=null, cloudBlob=null, selectedName='gopro.jpg', resultMode='none', aiMode='local';

  function imageUrl(path) {
    return '/videos/DCIM/' + path.split('/').map(encodeURIComponent).join('/');
  }
  function updateAiState(){
    const ready=!!(window.Android && Android.aiReady && Android.aiReady());
    $('sdAi').disabled=!ready || !sourceImage;
    $('sdCloud').disabled=!sourceBlob;
    $('sdCloud').hidden=aiMode!=='cloud';
    $('sdCloudConsent').checked=false;
    $('sdAi').hidden=aiMode!=='local';
    $('sdCloudNotice').hidden=aiMode!=='cloud';
    $('sdModeLocal').setAttribute('aria-pressed',aiMode==='local'?'true':'false');
    $('sdModeCloud').setAttribute('aria-pressed',aiMode==='cloud'?'true':'false');
    $('sdDownload').hidden=ready || aiMode==='cloud';
    $('sdAiStatus').textContent=aiMode==='cloud'
      ? 'Nube seleccionada: Retinexformer. La fotografía solo se sube al marcar la autorización y pulsar Mejorar en nube.'
      : (ready
        ? 'Modo local listo: NAFNet SIDD + recuperación tonal conservadora. La fotografía permanece en el teléfono.'
        : 'Modo local: NAFNet no instalado. Descarga inicial de 117 MB; después funciona sin Internet.');
  }
  function showProgress(percent, message, indeterminate=false) {
    const bar=$('sdProgress'), label=$('sdProgressText');
    bar.hidden=false; label.hidden=false;
    if(indeterminate) bar.removeAttribute('value');
    else { bar.max=100; bar.value=Math.max(0,Math.min(100,percent)); }
    label.textContent=message;
    $('sdAiStatus').textContent=message;
  }
  function hideProgress() {
    $('sdProgress').hidden=true; $('sdProgressText').hidden=true;
  }
  let modelDownloadRunning=false;
  window.onAiProgress = (percent,message) => {
    showProgress(percent,message,false);
    if(modelDownloadRunning && percent>1 && percent<100)
      $('sdDownload').textContent='Descargando NAFNet · '+percent+'%';
  };
  window.onAiStatus = message => {
    $('sdAiStatus').textContent=message;
  };
  window.onAiModelReady = () => {
    modelDownloadRunning=false;
    $('sdDownload').disabled=false;
    $('sdDownload').textContent='Modelo instalado';
    $('sdProgress').value=100;
    $('sdProgressText').textContent='Modelo instalado y listo.';
    updateAiState();
    $('sdAiStatus').textContent='Modelo NAFNet instalado y verificado. Ya puedes mejorar fotografías.';
    setTimeout(hideProgress,1800);
  };
  window.onAiError = message => {
    modelDownloadRunning=false;
    $('sdAiStatus').textContent=message;
    $('sdDownload').disabled=false;
    $('sdDownload').textContent='Reintentar descarga NAFNet';
    updateAiState();
    $('sdAi').disabled=!sourceImage || !Android.aiReady();
    $('sdCloud').disabled=!sourceBlob;
    showProgress(0,message);
  };
  window.onAiDone = (dataUrl, name) => {
    result.src=dataUrl;
    result.hidden=false;
    resultMode='ai';
    $('sdSave').disabled=false;
    $('sdAi').disabled=false;$('sdCloud').disabled=!sourceBlob;
    $('sdAiStatus').textContent='Mejora neuronal terminada. La vista previa es reducida; al guardar se conserva la resolución original.';
    $('sdProgress').value=100;
    $('sdProgressText').textContent='Procesamiento terminado.';
  };
  window.onAiSaveProgress = (percent,message) => showProgress(percent,message,false);
  window.onAiSaveStart = () => {
    $('sdSave').disabled=true;
    showProgress(0,'Guardando fotografía en Galería/GoPro/Enhanced…',true);
  };
  window.onAiSaved = (ok,message) => {
    $('sdSave').disabled=false;
    $('sdAiStatus').textContent=message;
    $('sdProgressText').textContent=message;
    $('sdProgress').value=ok?100:0;
  };

  async function loadGallery() {
    grid.replaceChildren(); selected=null; sourceImage=null; sourceBlob=null; processedCanvas=null; cloudBlob=null; resultMode='none';
    preview.hidden=true; result.hidden=true;
    $('sdQuick').disabled=$('sdAi').disabled=$('sdSave').disabled=$('sdReset').disabled=$('sdSaveOriginal').disabled=true;
    status.textContent='Consultando archivos de la GoPro…';
    updateAiState();
    try {
      if (!window.Android || typeof Android.mediaList !== 'function')
        throw new Error('El puente Android.mediaList no está disponible.');
      const data = JSON.parse(Android.mediaList());
      if (data.error) throw new Error(data.error + (data.hint ? ' ' + data.hint : ''));
      const files=(data.media||[]).flatMap(folder=>(folder.fs||[])
        .filter(file=>{const n=(file.n||'').toLowerCase();return n.endsWith('.jpg')||n.endsWith('.jpeg');})
        .map(file=>({path:folder.d+'/'+file.n,name:file.n})))
        .sort((a,b)=>b.path.localeCompare(a.path));
      if(!files.length){status.textContent='No se encontraron fotografías JPG en la tarjeta SD.';return;}
      for(const file of files){
        const b=document.createElement('button'), im=document.createElement('img');
        im.loading='lazy'; im.alt=file.name; im.src=imageUrl(file.path);
        b.title=file.name; b.append(im);
        b.onclick=()=>selectPhoto(file);
        grid.append(b);
      }
      status.textContent=files.length+' fotografías JPG encontradas. Toca una miniatura para abrirla.';
      updateAiState();
    }catch(e){status.textContent='No se pudo leer la SD: '+e.message;}
  }

  async function selectPhoto(file){
    selected=file; selectedName=file.name; processedCanvas=null; cloudBlob=null; resultMode='none'; result.hidden=true;
    preview.hidden=false; preview.src=imageUrl(file.path);
    $('sdSelected').textContent='Cargando '+file.name+'…';
    $('sdSave').disabled=true;
    try{
      const response=await fetch(imageUrl(file.path),{cache:'no-store'});
      if(!response.ok)throw new Error('HTTP '+response.status+' al descargar foto');
      const blob=await response.blob();
      sourceBlob=blob;
      sourceImage=await createImageBitmap(blob);
      $('sdSelected').textContent=file.name+' · '+sourceImage.width+' × '+sourceImage.height+' · original de solo lectura';
      $('sdQuick').disabled=false; $('sdReset').disabled=false; $('sdSaveOriginal').disabled=false;
      updateAiState();
    }catch(e){$('sdSelected').textContent='No se pudo abrir la fotografía: '+e.message;sourceImage=null;updateAiState();}
  }

  function quickEnhance(){
    if(!sourceImage)return;
    status.textContent='Aplicando mejora rápida local…';
    const c=document.createElement('canvas');c.width=sourceImage.width;c.height=sourceImage.height;
    const ctx=c.getContext('2d',{willReadFrequently:true});
    ctx.drawImage(sourceImage,0,0);
    const frame=ctx.getImageData(0,0,c.width,c.height),p=frame.data;
    for(let i=0;i<p.length;i+=4)for(let k=0;k<3;k++){
      let v=p[i+k]/255;v=Math.min(1,Math.max(0,v*1.12));v=(v-.5)*1.06+.5;
      p[i+k]=Math.round(Math.min(1,Math.max(0,v))*255);
    }
    ctx.putImageData(frame,0,0);
    const soft=document.createElement('canvas');soft.width=c.width;soft.height=c.height;
    const sx=soft.getContext('2d');sx.filter='blur(1.2px)';sx.drawImage(c,0,0);
    const base=ctx.getImageData(0,0,c.width,c.height), blur=sx.getImageData(0,0,c.width,c.height);
    for(let i=0;i<base.data.length;i+=4)for(let k=0;k<3;k++)
      base.data[i+k]=Math.max(0,Math.min(255,base.data[i+k]+(base.data[i+k]-blur.data[i+k])*.18));
    ctx.putImageData(base,0,0);
    processedCanvas=c;result.src=c.toDataURL('image/jpeg',.96);result.hidden=false;
    resultMode='quick';$('sdSave').disabled=false;status.textContent='Mejora rápida aplicada. No es IA.';
  }

  async function runCloudAi(){
    if(!sourceBlob || !selected)return;
    const button=$('sdCloud');
    if(!$('sdCloudConsent').checked){
      showProgress(0,'Para usar IA en nube, marca primero la autorización de envío.');
      return;
    }
    if(sourceBlob.size>15*1024*1024){
      showProgress(0,'La fotografía supera 15 MB. Usa IA local o selecciona una versión más ligera.');
      return;
    }
    button.disabled=true;$('sdAi').disabled=true;$('sdSave').disabled=true;
    cloudBlob=null;
    showProgress(0,'Preparando conexión a Internet sin perder la configuración Wi-Fi de la GoPro…',true);
    let internetBound=false;
    try{
      const networkMessage=Android.useInternetForCloud();
      if(!networkMessage || !networkMessage.startsWith('Internet disponible'))
        throw new Error(networkMessage||'No hay una red de Internet disponible.');
      internetBound=true;
      showProgress(2,'Conectando con Retinexformer en Hugging Face…',true);
      const {Client}=await import('https://cdn.jsdelivr.net/npm/@gradio/client/dist/index.min.js');
      const app=await Client.connect('CaiYuanhao/Retinexformer');
      showProgress(5,'Subiendo fotografía a la nube…',true);
      const response=await app.predict('/enhance',[sourceBlob,'LOL_v1.pth',1.0,1280,false,1.0]);
      const output=response && response.data && response.data[0];
      const outputUrl=typeof output==='string'?output:(output && (output.url||output.path));
      if(!outputUrl)throw new Error('Retinexformer no devolvió una imagen. Respuesta inesperada.');
      showProgress(90,'Descargando resultado procesado…',true);
      const resolvedUrl=new URL(outputUrl,'https://caiyuanhao-retinexformer.hf.space/').href;
      const imageResponse=await fetch(resolvedUrl);
      if(!imageResponse.ok)throw new Error('No se pudo descargar el resultado HTTP '+imageResponse.status);
      const rawCloudBlob=await imageResponse.blob();
      if(!rawCloudBlob.type.startsWith('image/'))throw new Error('El servidor no devolvió un archivo de imagen.');
      const cloudBitmap=await createImageBitmap(rawCloudBlob);
      const cloudCanvas=document.createElement('canvas');
      cloudCanvas.width=cloudBitmap.width;cloudCanvas.height=cloudBitmap.height;
      cloudCanvas.getContext('2d').drawImage(cloudBitmap,0,0);cloudBitmap.close();
      cloudBlob=await new Promise((resolve,reject)=>cloudCanvas.toBlob(
        blob=>blob?resolve(blob):reject(new Error('No se pudo preparar el resultado de nube.')),'image/jpeg',.97));
      result.src=URL.createObjectURL(cloudBlob);result.hidden=false;
      resultMode='cloud';$('sdSave').disabled=false;
      showProgress(100,'Retinexformer terminó. Compara el resultado antes de guardarlo.');
      $('sdAiStatus').textContent='Mejora en nube terminada. Modelo Retinexformer · Hugging Face ZeroGPU.';
    }catch(e){
      const message=e && e.message?e.message:String(e);
      showProgress(0,'No se pudo completar la mejora en nube: '+message);
      $('sdAiStatus').textContent='La nube no está disponible. Puedes usar IA local sin enviar la fotografía.';
    }finally{
      if(internetBound){try{Android.restoreCameraNetwork();}catch(ignore){}}
      button.disabled=!sourceBlob;$('sdAi').disabled=!sourceImage||!Android.aiReady();
    }
  }

  function runAi(){
    if(!sourceImage || !Android.aiReady())return;
    $('sdAi').disabled=true;$('sdCloud').disabled=true;$('sdSave').disabled=true;
    cloudBlob=null;
    status.textContent='Preparando fotografía para NAFNet…';
    if(!sourceBlob) { status.textContent='No se conservó el archivo original. Vuelve a seleccionar la foto.'; $('sdAi').disabled=false; return; }
    showProgress(0,'Preparando archivo original sin recomprimir…');
    const reader=new FileReader();
    reader.onload=()=>{
      const url=String(reader.result);
      Android.enhanceAi(url.substring(url.indexOf(',')+1),parseInt($('sdStrength').value,10),$('sdDocumentMode').checked,$('sdFisheye').checked);
    };
    reader.onerror=()=>{status.textContent='No se pudo leer el archivo original.';$('sdAi').disabled=false;};
    reader.readAsDataURL(sourceBlob);
  }

  $('sdToggle').onclick=()=>{const content=$('sdContent');content.hidden=!content.hidden;if(!content.hidden)loadGallery();};
  $('sdReload').onclick=loadGallery;
  $('sdQuick').onclick=quickEnhance;
  $('sdAi').onclick=runAi;
  $('sdModeLocal').onclick=()=>{aiMode='local';updateAiState();};
  $('sdModeCloud').onclick=()=>{aiMode='cloud';updateAiState();};
  $('sdCloud').onclick=runCloudAi;
  $('sdDownload').onclick=()=>{
    if(modelDownloadRunning)return;
    if(!window.Android || typeof Android.downloadAiModel!=='function'){
      showProgress(0,'Error: el puente Android no está disponible. Cierra y vuelve a abrir la aplicación.');
      return;
    }
    modelDownloadRunning=true;
    $('sdDownload').disabled=true;
    $('sdDownload').textContent='Preparando descarga…';
    showProgress(0,'Iniciando descarga de NAFNet (117 MB). No cierres la aplicación…');
    try {
      Android.downloadAiModel();
    } catch(e) {
      modelDownloadRunning=false;
      $('sdDownload').disabled=false;
      $('sdDownload').textContent='Reintentar descarga NAFNet';
      showProgress(0,'No se pudo iniciar la descarga: '+(e.message||e));
    }
  };
  $('sdStrength').oninput=()=>{$('sdStrengthValue').textContent=$('sdStrength').value+'%';};
  $('sdReset').onclick=()=>{processedCanvas=null;resultMode='none';result.hidden=true;$('sdSave').disabled=true;status.textContent='Vista original. No se ha modificado el archivo de la SD.';};
  $('sdSaveOriginal').onclick=async()=>{
    if(!sourceBlob||!selected)return;
    const button=$('sdSaveOriginal');button.disabled=true;
    status.textContent='Copiando original de la tarjeta SD a Galería/GoPro/Originals…';
    try{
      const data=await new Promise((resolve,reject)=>{
        const reader=new FileReader();reader.onload=()=>resolve(String(reader.result).split(',')[1]);
        reader.onerror=reject;reader.readAsDataURL(sourceBlob);
      });
      const result=Android.saveOriginalFromSd(data,selectedName);
      status.textContent=result||'No se recibió confirmación del guardado.';
    }catch(e){status.textContent='No se pudo guardar el original: '+e.message;}
    finally{button.disabled=false;}
  };
  $('sdSave').onclick=()=>{
    if(resultMode==='ai'){
      if(!sourceBlob){status.textContent='No se encontró el original para copiar EXIF y calcular SHA-256.';return;}
      $('sdSave').disabled=true;
      const reader=new FileReader();
      reader.onload=()=>{
        const dataUrl=String(reader.result);
        const adjustments={
          engine:'NAFNet SIDD width-32',
          strength_percent:parseInt($('sdStrength').value,10),
          document_mode:$('sdDocumentMode').checked,
          fisheye_correction:$('sdFisheye').checked,
          local_processing:true,
          generated_objects:false,
          face_restoration:false
        };
        Android.saveAiResult(dataUrl.substring(dataUrl.indexOf(',')+1),JSON.stringify(adjustments),$('sdDocumentMode').checked);
      };
      reader.onerror=()=>{$('sdSave').disabled=false;status.textContent='No se pudo leer el original para preservar EXIF.';};
      reader.readAsDataURL(sourceBlob);
    }else if(resultMode==='cloud' && cloudBlob && sourceBlob){
      const read64=b=>new Promise((resolve,reject)=>{
        const r=new FileReader();r.onload=()=>resolve(String(r.result).split(',')[1]);r.onerror=reject;r.readAsDataURL(b);
      });
      Promise.all([read64(cloudBlob),read64(sourceBlob)]).then(([edited64,original64])=>{
        Android.saveEditedPhoto(edited64,original64,'nube_'+selectedName.replace(/[^A-Za-z0-9_.-]/g,'_'),
          JSON.stringify({engine:'Retinexformer',provider:'Hugging Face ZeroGPU',mode:'cloud',generative:false,face_restoration:false}),false);
      }).catch(e=>{status.textContent='No se pudo preparar la imagen de nube: '+e.message;$('sdSave').disabled=false;});
    }else if(resultMode==='quick' && processedCanvas && sourceBlob){
      const editedBlob= new Promise(resolve=>processedCanvas.toBlob(resolve,'image/jpeg',.97));
      const read64=b=>new Promise((resolve,reject)=>{
        const r=new FileReader();r.onload=()=>resolve(String(r.result).split(',')[1]);r.onerror=reject;r.readAsDataURL(b);
      });
      Promise.all([editedBlob,Promise.resolve(sourceBlob)]).then(async([edited,original])=>{
        const [edited64,original64]=await Promise.all([read64(edited),read64(original)]);
        Android.saveEditedPhoto(edited64,original64,'mejorada_'+selectedName.replace(/[^A-Za-z0-9_.-]/g,'_'),
          JSON.stringify({engine:'quick-local',profile:'faithful'}),false);
      }).catch(e=>{status.textContent='No se pudo preservar EXIF: '+e.message;$('sdSave').disabled=false;});
    }
  };
})();