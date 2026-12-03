(()=>{'use strict';const $=(s)=>document.querySelector(s),$$=s=>[...document.querySelectorAll(s)];const reduced=matchMedia('(prefers-reduced-motion: reduce)');const reveals=$$('.reveal');if('IntersectionObserver'in window&&!reduced.matches){const io=new IntersectionObserver(es=>{for(const e of es)if(e.isIntersecting){e.target.classList.add('visible');io.unobserve(e.target)}},{threshold:.07});document.documentElement.classList.add('js');for(const e of reveals)io.observe(e)}else reveals.forEach(e=>e.classList.add('visible'));const nav=$('#nav-links'),menu=$('.menu');function closeMenu(){nav.classList.remove('open');menu.setAttribute('aria-expanded','false');menu.setAttribute('aria-label','Open menu')}menu.addEventListener('click',()=>{const open=nav.classList.toggle('open');menu.setAttribute('aria-expanded',String(open));menu.setAttribute('aria-label',open?'Close menu':'Open menu')});nav.addEventListener('click',e=>{if(e.target.closest('a'))closeMenu()});document.addEventListener('keydown',e=>{if(e.key==='Escape')closeMenu()});let frame=0;function updateScroll(){frame=0;const max=document.documentElement.scrollHeight-innerHeight;$('.reading-line').style.transform='scaleX('+(max>0?Math.min(1,scrollY/max):0)+')'}addEventListener('scroll',()=>{if(!frame)frame=requestAnimationFrame(updateScroll)},{passive:true});updateScroll();
if($('#gallery-img')){const screens=[
['current-player','Now playing.','Artwork takes the lead, with playback controls right where you need them.','#493e57','current'],
['current-home','A little discovery.','Personal recommendations and recently played tracks, in a space of your own.','#534c55','current'],
['current-search','Follow the feeling.','Search for music or discover something through moods and moments.','#66534a','current'],
['current-library','Your collection.','Keep imports, cached tracks and local music organized together.','#484952','current'],
['player','Now playing.','Earlier player design, preserved as part of the interface archive.','#55476b','archive'],
['home','A little discovery.','Earlier home screen and its artwork-led recommendations.','#62606b','archive'],
['search','Follow the feeling.','Earlier mood and discovery screen.','#60504c','archive'],
['library','Your collection.','Earlier library and import interface.','#494b65','archive'],
['styles','A style for you.','Explore player styles in this archived customization preview.','#594873','archive'],
['audiolab','Tune the experience.','Earlier Audio Lab interface with equalizer and audio effects.','#4a5060','archive']];
let current=0,revision=0;const img=$('#gallery-img'),tabs=$$('[data-screen]'),editions=$$('[data-edition]'),base='pippo-v3/assets/';
function updateEdition(edition){editions.forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.edition===edition)));tabs.forEach(b=>b.hidden=b.dataset.collection!==edition)}
function select(i){current=(i+screens.length)%screens.length;const data=screens[current],id=++revision,src=base+data[0]+'.webp',label=String(current+1).padStart(2,'0')+' / '+screens.length;updateEdition(data[4]);$('#gallery-title').textContent=data[1];$('#gallery-desc').textContent=data[2];$('#gallery-number').textContent=label;$('#gallery-count').textContent=label;$('#gallery-caption').textContent=data[4]==='current'?'V0.1.8 / ACTUAL INTERFACE':'INTERFACE ARCHIVE / DESIGN REFERENCE';$('.gallery').style.setProperty('--atmosphere',data[3]);tabs.forEach((b,k)=>b.setAttribute('aria-pressed',String(k===current)));img.classList.add('switching');const pre=new Image();pre.onload=()=>{if(id!==revision)return;img.src=src;img.alt=(data[4]==='current'?'Pippo v0.1.8: ':'Archived interface: ')+data[1];img.classList.remove('switching');};pre.onerror=()=>{if(id===revision){img.src=src;img.alt='Interface image unavailable';img.classList.remove('switching')}};pre.src=src}
tabs.forEach((b,i)=>b.addEventListener('click',()=>select(i)));editions.forEach(b=>b.addEventListener('click',()=>{if(b.dataset.edition!==screens[current][4])select(b.dataset.edition==='current'?0:4)}));function step(delta){const first=screens[current][4]==='current'?0:4,count=first===0?4:6;select(first+(current-first+delta+count)%count)}$('#prev').addEventListener('click',()=>step(-1));$('#next').addEventListener('click',()=>step(1));$('.tabs').addEventListener('keydown',e=>{if(e.key==='ArrowRight'||e.key==='ArrowLeft'){e.preventDefault();const first=screens[current][4]==='current'?0:4,count=first===0?4:6;select(first+(current-first+(e.key==='ArrowRight'?1:count-1))%count);tabs[current].focus()}});const dialog=$('#lightbox');$('#screen-open').addEventListener('click',()=>{if(typeof dialog.showModal!=='function')return;$('#lightbox-image').src=base+screens[current][0]+'.webp';$('#lightbox-caption').textContent=screens[current][1]+(screens[current][4]==='current'?' — Pippo v0.1.8':' — archived interface');dialog.showModal()});$('.close').addEventListener('click',()=>dialog.close());dialog.addEventListener('click',e=>{if(e.target===dialog)dialog.close()});dialog.addEventListener('close',()=>$('#screen-open').focus());
}
if($('#wave')){const motion=$('#motion-toggle'),wave=$('#wave');let paused=reduced.matches;function setMotion(){wave.classList.toggle('paused',paused);motion.setAttribute('aria-pressed',String(paused));motion.setAttribute('aria-label',paused?'Play visualizer':'Pause visualizer');motion.querySelector('use').setAttribute('href',paused?'#i-play':'#i-pause')}motion.addEventListener('click',()=>{paused=!paused;setMotion()});setMotion();const modes={flac:['FLAC','Lossless source'],dac:['USB DAC','External output'],eq:['Audio Lab','Sound shaping']};$$('[data-signal]').forEach(b=>b.addEventListener('click',()=>{const key=b.dataset.signal;$('#signal-label').textContent=modes[key][0];$('#signal-detail').textContent=modes[key][1];$$('[data-signal]').forEach(x=>x.setAttribute('aria-pressed',String(x===b)));wave.querySelectorAll('i').forEach((bar,i)=>bar.style.setProperty('--h',(15+Math.round(Math.abs(Math.sin(i*(key==='eq'?.19:key==='dac'?.46:.32))*Math.cos(i*.091))*76))+'%'))}));
}
if($('#apk')){
  const repo='Bhavishyadalal/Pippo';
  const controller=new AbortController(),timeout=setTimeout(()=>controller.abort(),5000);
  const set=(id,value)=>{const el=$(id);if(el)el.textContent=value};
  fetch('https://api.github.com/repos/'+repo+'/releases/latest',{signal:controller.signal,cache:'no-store',headers:{Accept:'application/vnd.github+json'}})
    .then(r=>{if(!r.ok)throw Error('unavailable');return r.json()})
    .then(data=>{
      if(data.draft||data.prerelease||!/^v?\d+\.\d+\.\d+$/.test(data.tag_name))throw Error('invalid release');
      const apk=data.assets?.find(a=>/^Pippo-arm64-gms-release\.apk$/i.test(a.name));
      if(!apk||!Number.isFinite(apk.size)||apk.size<=0||typeof apk.browser_download_url!=='string'||!apk.browser_download_url.startsWith('https://github.com/'+repo+'/releases/download/'))throw Error('missing asset');
      const size=(apk.size/1000000).toFixed(2)+' MB';
      const digest=typeof apk.digest==='string'&&/^sha256:[a-f0-9]{64}$/i.test(apk.digest)?apk.digest.slice(7).toLowerCase():null;
      const updated=new Date(apk.updated_at);
      const date=Number.isFinite(updated.getTime())?new Intl.DateTimeFormat('en-US',{month:'long',day:'numeric',year:'numeric',timeZone:'UTC'}).format(updated):'Not reported';
      set('#version',data.tag_name);set('#release-meta','ARM64 GMS · '+size);set('#spec-release',data.tag_name);set('#spec-size',size);
      set('#asset-updated','APK updated '+date);set('#spec-updated',date);
      set('#checksum-label',data.tag_name+' APK SHA-256');set('#checksum',digest||'Not supplied by GitHub');
      const copy=$('#copy-checksum');if(copy)copy.disabled=!digest;
      set('#copy-status','');
      $('#apk').href=apk.browser_download_url;
      if(typeof data.html_url==='string'&&data.html_url.startsWith('https://github.com/'+repo+'/releases/tag/'))$('#release-link').href=data.html_url;
      set('#release-status','Live release data from GitHub.');
    }).catch(()=>{set('#release-status','GitHub live lookup unavailable. Showing recorded December 3, 2026 release metadata; confirm the checksum on GitHub before installing.')}).finally(()=>clearTimeout(timeout));
}
})();