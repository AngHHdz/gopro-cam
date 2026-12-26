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
    #sdLab input{width:100%}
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
      <div id="sdActions">
        <button id="sdEnhance" type="button" disabled>Mejora fiel local</button>
        <button id="sdSave" type="button" disabled>Guardar mejorada</button>
        <button id="sdReset" type="button" disabled>Ver original</button>
      </div>
      <img id="sdResult" hidden alt="Fotografía procesada">
      <p class="sdMuted">Procesamiento local conservador: exposición, contraste y nitidez básica. No es IA generativa. El modelo IA ONNX todavía no está integrado. El original de la SD nunca se modifica.</p>
      <p class="sdMuted" id="sdAiStatus">IA local: modelo pendiente.</p>
    </div>`;
  anchor.after(panel);

  const status=$('sdStatus'), grid=$('sdGrid'), preview=$('sdPreview'), result=$('sdResult');
  let selected=null, sourceImage=null, processedCanvas=null, selectedName='gopro.jpg';

  function imageUrl(path) {
    return '/videos/DCIM/' + path.split('/').map(encodeURIComponent).join('/');
  }

  async function loadGallery() {
    grid.replaceChildren(); selected=null; sourceImage=null; processedCanvas=null;
    preview.hidden=true; result.hidden=true;
    $('sdEnhance').disabled=$('sdSave').disabled=$('sdReset').disabled=true;
    status.textContent='Consultando archivos de la GoPro…';
    try {
      // La lista se consulta desde Java directamente al servidor multimedia :8080.
      // Así evitamos que WebView o el proxy local alteren la ruta o el puerto.
      if (!window.Android || typeof Android.mediaList !== 'function')
        throw new Error('El puente Android.mediaList no está disponible. Reinstala la APK actualizada.');
      const raw = Android.mediaList();
      const data = JSON.parse(raw);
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
      $('sdAiStatus').textContent='IA local: '+(window.Android?.aiStatus?.()||'estado no disponible');
    }catch(e){status.textContent='No se pudo leer la SD: '+e.message;}
  }

  async function selectPhoto(file){
    selected=file; selectedName=file.name; processedCanvas=null; result.hidden=true;
    preview.hidden=false; preview.src=imageUrl(file.path);
    $('sdSelected').textContent='Cargando '+file.name+'…';
    try{
      const response=await fetch(imageUrl(file.path),{cache:'no-store'});
      if(!response.ok)throw new Error('HTTP '+response.status+' al descargar foto');
      const blob=await response.blob();
      sourceImage=await createImageBitmap(blob);
      $('sdSelected').textContent=file.name+' · '+sourceImage.width+' × '+sourceImage.height+' · original de solo lectura';
      $('sdEnhance').disabled=false; $('sdReset').disabled=false;
    }catch(e){$('sdSelected').textContent='No se pudo abrir la fotografía: '+e.message;sourceImage=null;}
  }

  function faithfulEnhance(){
    if(!sourceImage)return;
    status.textContent='Aplicando mejora local conservadora…';
    const c=document.createElement('canvas');c.width=sourceImage.width;c.height=sourceImage.height;
    const ctx=c.getContext('2d',{willReadFrequently:true});
    ctx.drawImage(sourceImage,0,0);
    const frame=ctx.getImageData(0,0,c.width,c.height),p=frame.data;
    // Ajuste tonal moderado. No genera píxeles nuevos ni altera la geometría.
    const exposure=1.12, contrast=1.06;
    for(let i=0;i<p.length;i+=4){
      for(let k=0;k<3;k++){
        let v=p[i+k]/255;
        v=Math.min(1,Math.max(0,v*exposure));
        v=(v-.5)*contrast+.5;
        p[i+k]=Math.round(Math.min(1,Math.max(0,v))*255);
      }
    }
    ctx.putImageData(frame,0,0);
    // Enfoque suave por máscara de enfoque, aplicado con mezcla limitada.
    const soft=document.createElement('canvas');soft.width=c.width;soft.height=c.height;
    const sx=soft.getContext('2d');sx.filter='blur(1.2px)';sx.drawImage(c,0,0);
    const base=ctx.getImageData(0,0,c.width,c.height), blur=sx.getImageData(0,0,c.width,c.height);
    for(let i=0;i<base.data.length;i+=4)for(let k=0;k<3;k++)
      base.data[i+k]=Math.max(0,Math.min(255,base.data[i+k]+(base.data[i+k]-blur.data[i+k])*.22));
    ctx.putImageData(base,0,0);
    processedCanvas=c;result.src=c.toDataURL('image/jpeg',.96);result.hidden=false;
    $('sdSave').disabled=false;status.textContent='Mejora local aplicada. Revisa el resultado antes de guardarlo.';
  }

  $('sdToggle').onclick=()=>{const content=$('sdContent');content.hidden=!content.hidden;if(!content.hidden)loadGallery();};
  $('sdReload').onclick=loadGallery;
  $('sdEnhance').onclick=faithfulEnhance;
  $('sdReset').onclick=()=>{processedCanvas=null;result.hidden=true;$('sdSave').disabled=true;status.textContent='Vista original. No se ha modificado el archivo de la SD.';};
  $('sdSave').onclick=()=>{
    if(!processedCanvas)return;
    const data=processedCanvas.toDataURL('image/jpeg',.96).split(',')[1];
    const safe='mejorada_'+selectedName.replace(/[^A-Za-z0-9_.-]/g,'_');
    const ok=window.Android?.save?.(data,safe);
    status.textContent=ok?'Fotografía mejorada guardada en Galería/GoPro.':'No se pudo guardar la fotografía.';
  };
})();