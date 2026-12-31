export function wbDashboardUI(core){
  'use strict';
  const $=id=>document.getElementById(id);
  const text=(el,v)=>el.textContent=String(v);
  const element=(tag,value,cls)=>{const n=document.createElement(tag);if(value!==undefined)text(n,value);if(cls)n.className=cls;return n;};
  const status=(id,v,kind='')=>{const el=$(id);text(el,v);el.className='notice '+kind;};
  let registry=[],owner=null,token='',clock=0,selected=null,artifact=null,currentTrace=null,traceIndex=0;
  let board=Array.from({length:8},()=>Array(8).fill(0)),history=[],paint=true,last=null;
  const controller=()=>new AbortController();
  let abort=controller();
  const reset=()=>{clock++;abort.abort();abort=controller();registry=[];owner=null;token='';selected=null;renderLibrary();};
  async function get(path,bearer,signal){
    const response=await fetch(path,{headers:{Authorization:'Bearer '+bearer,Accept:'application/json'},cache:'no-store',credentials:'omit',redirect:'error',signal});
    if(!response.ok)throw new Error(response.status===401||response.status===403?'สิทธิ์ WB ไม่ถูกต้อง':response.status===503?'บริการ WB ยังไม่พร้อม':'HTTP '+response.status);
    const type=response.headers.get('Content-Type')||'';
    if(!type.toLowerCase().includes('application/json'))throw new Error('ไม่ใช่ข้อมูล JSON');
    const data=await response.json();
    return data;
  }
  function clearEvidence(){
    $('evidence').replaceChildren(element('p','เลือกบล็อกในคลังเพื่อดูหลักฐานภาพจริง'));
    $('shape-selected').textContent='ยังไม่ได้เลือก';
  }
  function drawMask(m){
    const spec=core.mask(m),g=element('div',undefined,'mask');
    g.style.gridTemplateColumns='repeat('+spec.w+',1fr)';
    m.split('/').join('').split('').forEach(bit=>g.append(element('span',undefined,bit==='1'?'on':'off')));
    g.setAttribute('role','img');g.setAttribute('aria-label',m);return g;
  }
  function renderLibrary(){
    $('cards').replaceChildren();clearEvidence();
    const profile=$('profile');
    const oldProfile=profile.value;
    const allProfiles=[...new Set(registry.map(i=>i.profile))].sort();
    profile.replaceChildren(element('option','ทุกโปรไฟล์'));profile.firstChild.value='';
    allProfiles.forEach(p=>{const o=element('option',p);o.value=p;profile.append(o);});if(allProfiles.includes(oldProfile))profile.value=oldProfile;
    renderFilters();
    text($('confirmed'),owner===null?'—':registry.length);
    text($('profiles'),owner===null?'—':allProfiles.length);
    $('export-registry').disabled=owner===null;
    refreshPlayShapes();
  }
  function renderFilters(){
    const filter=$('search').value.trim().toLowerCase(),p=$('profile').value;
    const items=registry.filter(i=>(!p||i.profile===p)&&(!filter||i.mask.toLowerCase().includes(filter)||i.id.includes(filter)||i.profile.toLowerCase().includes(filter)));
    const host=$('cards');host.replaceChildren();
    text($('library-count'),owner===null?'ยังไม่ได้โหลดคลัง':items.length+' รูปร่างในผลค้นหา');
    if(!items.length)host.append(element('p',owner===null?'เชื่อมต่อ Cloudflare เพื่อดูบล็อกจริง':'ไม่มีรูปร่างที่ตรงกับตัวกรอง','muted'));
    for(const v of items){
      const m=core.mask(v.mask),b=element('button',undefined,'shape-card');
      b.type='button';b.append(drawMask(v.mask),element('strong',m.w+'×'+m.h+' · '+m.cells.length+' ช่อง'),element('code',v.mask),element('small',v.profile));
      b.setAttribute('aria-label','ดูหลักฐาน '+v.mask+' ใน '+v.profile);b.addEventListener('click',()=>loadEvidence(v));host.append(b);
    }
  }
  async function loadEvidence(v){
    const epoch=clock,signal=abort.signal;
    selected=v.id;
    text($('shape-selected'),v.mask);
    const box=$('evidence');box.replaceChildren(drawMask(v.mask),element('p','ยืนยันโดยผู้ใช้ • ยังไม่ยืนยันกติกาเกม'),element('p',new Date(v.confirmed_ms).toLocaleString('th-TH')),element('code',v.crop_sha256),element('p','กำลังอ่านหลักฐาน…','muted'));
    try{
      const e=await get('/v1/wb/shapes/'+v.id+'/evidence',token,signal),bytes=core.crop(e,v.id,v.crop_sha256);
      const digest=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes)),x=>x.toString(16).padStart(2,'0')).join('');
      if(digest!==v.crop_sha256)throw new Error('หลักฐาน checksum ไม่ตรง');
      if(clock!==epoch||selected!==v.id)return;
      box.lastChild.remove();const img=element('img');img.className='crop';img.alt='ภาพบล็อกจริงที่เจ้าของยืนยัน';img.src='data:image/png;base64,'+e.crop_png;box.append(img,element('p','SHA-256 ตรงกับคลัง Cloudflare','good'));
    }catch(e){if(clock===epoch&&selected===v.id)text(box.lastChild,'อ่านภาพไม่ได้: '+e.message);}
  }
  async function connect(e){
    e?.preventDefault();const key=$('token').value.trim();if(!key)return;
    reset();$('token').value='';token=key;const epoch=clock,signal=abort.signal;
    $('connect').disabled=true;status('connection','กำลังตรวจสิทธิ์และโหลดคลัง…');
    try{
      const session=await get('/v1/wb/session',token,signal);
      if(session?.schema!==1||typeof session.owner!=='string')throw new Error('session schema');
      const seen=new Set(),items=[];let cursor=null;
      do{
        if(cursor!==null){if(seen.has(cursor))throw new Error('cursor ซ้ำ');seen.add(cursor);}
        const p=core.page(await get('/v1/wb/shapes'+(cursor?'?after='+encodeURIComponent(cursor):''),token,signal));
        if(p.owner!==session.owner)throw new Error('เจ้าของข้อมูลไม่ตรง');
        items.push(...p.items);cursor=p.next;if(items.length>256||seen.size>256)throw new Error('เกินขนาดคลัง');
      }while(cursor!==null);
      core.library(items);
      if(clock!==epoch)return;
      owner=session.owner;registry=items;renderLibrary();status('connection','เชื่อมต่อคลังของคุณแล้ว ('+items.length+' รูปร่างที่ยืนยัน)','good');
      text($('sync-time'),new Date().toLocaleString('th-TH'));
      $('disconnect').disabled=false;
    }catch(err){if(epoch===clock){reset();status('connection','โหลดคลังไม่สำเร็จ: '+err.message,'bad');}}
    finally{if(clock===epoch||owner===null)$('connect').disabled=false;}
  }
  function logout(){reset();$('token').value='';$('connect').disabled=false;$('disconnect').disabled=true;text($('sync-time'),'—');status('connection','ออกจากคลังแล้ว • ไม่บันทึกกุญแจในเบราว์เซอร์');}
  function download(name,data){const url=URL.createObjectURL(new Blob([data],{type:'application/json'})),link=element('a');link.href=url;link.download=name;link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);}
  function exportRegistry(){
    if(owner===null)return;
    const profiles=[...new Set(registry.map(i=>i.profile))];
    download('wb-cloud-confirmed-shapes.json',JSON.stringify({schema:1,source:'cloud_confirmed_registry',retrieved_at:new Date().toISOString(),profiles,items:registry},null,2));
  }
  function refreshPlayShapes(){
    const host=$('piece');const old=host.value;
    host.replaceChildren(element('option','เลือกบล็อกจากคลัง'));host.firstChild.value='';
    const p=$('sim-profile');const oldp=p.value;
    p.replaceChildren(element('option','เลือกโปรไฟล์'));p.firstChild.value='';
    [...new Set(registry.map(i=>i.profile))].forEach(id=>{const o=element('option',id);o.value=id;p.append(o);});
    if([...p.options].some(o=>o.value===oldp))p.value=oldp;
    if(p.options.length===2)p.selectedIndex=1;
    registry.filter(v=>v.profile===p.value).forEach(v=>{const o=element('option',v.mask);o.value=v.id;host.append(o);});
    if([...host.options].some(o=>o.value===old))host.value=old;
    if(!host.value&&host.options.length===2)host.selectedIndex=1;
    drawBoard();
  }
  function boardView(host,b,click,clears){
    host.replaceChildren();host.className='board';
    for(let y=0;y<8;y++)for(let x=0;x<8;x++){
      const c=element(click?'button':'span',undefined,b[y][x]?'filled':'empty');
      c.setAttribute('aria-label',(y+1)+','+(x+1)+(b[y][x]?' มีบล็อก':' ว่าง'));
      if(clears&&(clears.rows.includes(y)||clears.columns.includes(x)))c.classList.add('cleared');
      if(click){c.type='button';c.addEventListener('click',()=>click(x,y));}
      host.append(c);
    }
  }
  function drawBoard(){
    boardView($('board'),board,(x,y)=>{
      if(paint){history.push({board:core.validateBoard(board),last});board[y][x]=1-board[y][x];last=null;status('sim-message','กระดานที่คุณตั้งเอง ไม่ใช่ข้อมูลเกมจริง');}
      else{
        const piece=registry.find(i=>i.id===$('piece').value&&i.profile===$('sim-profile').value);
        if(!piece){status('sim-message','เลือกบล็อกที่ยืนยันแล้วก่อน','bad');return;}
        try{const t=core.place(board,piece.mask,x,y);history.push({board:core.validateBoard(board),last});board=t.after;last=t;status('sim-message','แตก '+t.rows.length+' แถว และ '+t.columns.length+' คอลัมน์พร้อมกัน','good');}
        catch(e){status('sim-message','วางไม่ได้: ชนบล็อกหรือออกนอกกระดาน','bad');return;}
      }
      drawBoard();
    },null);
    $('paint').setAttribute('aria-pressed',String(paint));
    text($('paint'),paint?'ตั้งกระดาน ✓':'ตั้งกระดาน');$('undo').disabled=!history.length;
    const target=$('placed');target.replaceChildren();
    if(last){target.append(element('h3','ก่อนแตก'),element('div'));boardView(target.lastChild,last.placed,null,last);}
  }
  function traceRender(){
    const host=$('trace-detail');host.replaceChildren();
    if(!currentTrace){$('trace-nav').hidden=true;return;}
    $('trace-nav').hidden=false;text($('trace-summary'),currentTrace.steps.length+' การวาง • '+currentTrace.visitedNodes+' สถานะ • '+currentTrace.elapsedMs+' ms • '+currentTrace.termination);
    const step=currentTrace.steps[traceIndex];$('trace-prev').disabled=traceIndex===0;$('trace-next').disabled=traceIndex+1>=currentTrace.steps.length;
    if(!step){host.append(element('p','ไม่มีการวางใน trace นี้'));return;}
    text($('trace-step'),(traceIndex+1)+' / '+currentTrace.steps.length);
    const row=element('div',undefined,'trace-boards');
    for(const [name,b,clears]of[['ก่อนวาง',step.before,null],['หลังวาง / แนวที่แตก',step.placed,step],['หลังแตก',step.after,null]]){const col=element('div');col.append(element('h3',name),element('div'));boardView(col.lastChild,b,null,clears);row.append(col);}
    host.append(drawMask(step.mask),element('p','ช่อง '+(step.slot+1)+' · ตำแหน่ง ('+step.x+', '+step.y+') · ลบ '+step.removed+' ช่อง'),row);
  }
  async function importArtifact(){
    const file=$('artifact').files[0];if(!file)return;
    currentTrace=null;traceIndex=0;artifact=null;$('artifact-preview').textContent='';traceRender();
    try{
      if(file.size>8*1024*1024)throw new Error('ไฟล์ใหญ่กว่า 8 MB');
      const j=JSON.parse(await file.text());artifact=core.inspectArtifact(j);
      const candidate=j.search_trace??j.trace??(Array.isArray(j.steps)?j:null);
      if(candidate){currentTrace=core.trace(candidate);traceRender();}
      text($('artifact-preview'),JSON.stringify(j,null,2).slice(0,180000));
      status('artifact-message','นำเข้า '+file.name+' • '+artifact.type+' • ตรวจโครงสร้างในเครื่องแล้ว ไม่ใช่การยืนยันจาก Cloudflare', 'good');
    }catch(e){status('artifact-message','อ่านไฟล์ไม่ได้: '+e.message,'bad');artifact=null;currentTrace=null;traceRender();}
    finally{$('artifact').value='';}
  }
  function commandRender(){
    try{const mode=$('mode').value;const params={mode,games:Number($('games').value),seed:Number($('seed').value),maxBatches:Number($('max-batches').value),beam:Number($('beam').value),checkpoint:Number($('checkpoint').value),evalGames:Number($('eval-games').value),resume:$('resume').checked};text($('commands'),core.commands(params));$('copy-command').disabled=false;}
    catch(e){text($('commands'),'ค่าฝึกไม่ถูกต้อง');$('copy-command').disabled=true;}
  }
  $('connect-form').addEventListener('submit',connect);$('disconnect').addEventListener('click',logout);
  $('search').addEventListener('input',renderFilters);$('profile').addEventListener('change',renderFilters);$('export-registry').addEventListener('click',exportRegistry);
  $('sim-profile').addEventListener('change',refreshPlayShapes);
  $('paint').addEventListener('click',()=>{paint=!paint;drawBoard();});
  $('undo').addEventListener('click',()=>{if(history.length){const h=history.pop();board=h.board;last=h.last;drawBoard();}});
  $('reset-board').addEventListener('click',()=>{history.push({board:core.validateBoard(board),last});board=Array.from({length:8},()=>Array(8).fill(0));last=null;drawBoard();});
  $('artifact').addEventListener('change',importArtifact);
  $('trace-prev').addEventListener('click',()=>{if(traceIndex>0){traceIndex--;traceRender();}});
  $('trace-next').addEventListener('click',()=>{if(traceIndex+1<currentTrace.steps.length){traceIndex++;traceRender();}});
  $('training-form').addEventListener('input',commandRender);
  $('copy-command').addEventListener('click',async()=>{try{await navigator.clipboard.writeText($('commands').textContent);status('train-message','คัดลอกคำสั่งแล้ว');}catch{status('train-message','เลือกและคัดลอกข้อความคำสั่งด้านบนด้วยตนเอง');}});
  $('export-command').addEventListener('click',()=>{const command=$('commands').textContent;if(!$('copy-command').disabled){const url=URL.createObjectURL(new Blob([command+'\n'],{type:'text/plain'})),a=element('a');a.href=url;a.download='wb-training-commands.txt';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);}});
  renderLibrary();commandRender();drawBoard();traceRender();
}
