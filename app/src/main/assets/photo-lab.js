(() => {
  const $ = id => document.getElementById(id);
  const style = document.createElement('style');
  style.textContent = `
    #sdLab{margin:12px 0;padding:12px;border:1px solid var(--line);border-radius:12px;text-align:left}
    #sdGrid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px;margin-top:10px}
    #sdGrid button{padding:4px;min-width:0}
    #sdGrid img{width:100%;aspect-ratio:1;object-fit:cover;border-radius:7px;display:block}
    #sdPreview{width:100%;max-height:55vh;object-fit:contain;background:#07121a;border-radius:8px}
    .sdMuted{font-size:12px;color:#a9bdc7}
  `;
  document.head.append(style);
  const anchor = $('see')?.parentElement || $('modes');
  if (!anchor || $('sdLab')) return;
  const panel = document.createElement('section');
  panel.id = 'sdLab';
  panel.innerHTML = `
    <button id="sdToggle" type="button">Galería de tarjeta SD</button>
    <div id="sdContent" hidden>
      <p class="sdMuted" id="sdStatus">Leyendo tarjeta…</p>
      <div id="sdGrid"></div>
      <img id="sdPreview" hidden alt="Vista previa de fotografía SD">
      <p class="sdMuted" id="sdAiStatus"></p>
    </div>`;
  anchor.after(panel);
  const status = $('sdStatus'), grid = $('sdGrid'), preview = $('sdPreview');
  $('sdToggle').onclick = async () => {
    const content = $('sdContent');
    content.hidden = !content.hidden;
    if (content.hidden || grid.dataset.loaded === '1') return;
    status.textContent = 'Consultando archivos de la GoPro…';
    try {
      const response = await fetch('/gpMediaList', {cache:'no-store'});
      if (!response.ok) throw new Error('No se pudo consultar gpMediaList');
      const data = await response.json();
      const files = (data.media || []).flatMap(folder =>
        (folder.fs || [])
          .filter(file => /\\.(jpe?g)$/i.test(file.n || ''))
          .map(file => ({path: folder.d + '/' + file.n, name:file.n}))
      ).sort((a,b) => a.name.localeCompare(b.name));
      grid.replaceChildren();
      for (const file of files) {
        const button = document.createElement('button');
        const img = document.createElement('img');
        img.loading = 'lazy';
        img.alt = file.name;
        img.src = '/videos/DCIM/' + file.path.split('/').map(encodeURIComponent).join('/');
        button.append(img);
        button.title = file.name;
        button.onclick = () => {
          preview.src = img.src;
          preview.hidden = false;
          status.textContent = file.name + ' — original de la SD (solo lectura)';
        };
        grid.append(button);
      }
      grid.dataset.loaded = '1';
      status.textContent = files.length + ' fotografías JPG encontradas en la tarjeta SD.';
      $('sdAiStatus').textContent = 'Motor IA local: ' + Android.aiStatus();
    } catch (error) {
      status.textContent = 'Error al leer la tarjeta SD: ' + error.message;
    }
  };
})();