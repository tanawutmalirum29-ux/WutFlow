export function wbDashboardUI(core){
  'use strict';
  const $=id=>document.getElementById(id);
  const text=(el,v)=>el.textContent=String(v);
  const element=(tag,value,cls)=>{const n=document.createElement(tag);if(value!==undefined)text(n,value);if(cls)n.className=cls;return n;};
  const status=(id,v,kind='')=>{const el=$(id);text(el,v);el.className='notice '+kind;};
  let observations=[],observationLoaded=false,reviewDecisions=new Map(),reviewDecisionPng=new Map(),reviewGeneration=0,reviewRetrieved=new Map(),reviewPng=new Map(),registry=[],owner=null,token='',clock=0,selected=null,artifact=null,currentTrace=null,traceIndex=0,tracePlanIndex=0;
  let board=Array.from({length:8},()=>Array(8).fill(0)),history=[],paint=true,last=null;
  const controller=()=>new AbortController();
  let abort=controller();
  const reset=()=>{clock++;abort.abort();abort=controller();registry=[];observations=[];observationLoaded=false;reviewDecisions.clear();reviewDecisionPng.clear();owner=null;token='';selected=null;renderLibrary();renderObservations();$('artifact-latest').replaceChildren();status('export-message','');status('observations-message','ยังไม่ได้โหลดประวัติ');};
  async function get(path,bearer,signal,plain=false){
    const response=await fetch(path,{headers:{Authorization:'Bearer '+bearer,Accept:'application/json'},cache:'no-store',credentials:'omit',redirect:'error',signal});
    if(!response.ok)throw new Error(response.status===401||response.status===403?'สิทธิ์ WB ไม่ถูกต้อง':response.status===503?'บริการ WB ยังไม่พร้อม':'HTTP '+response.status);
    if(plain){const raw=await response.text();if(raw.length>64)throw new Error('pointer length');return raw;}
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
    g.style.gridTemplateColumns='repeat('+spec.w+',minmax(0,1fr))';g.style.setProperty('--mask-size',(spec.w*18+(spec.w-1)*2)+'px');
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
    $('export-registry').disabled=owner===null;$('load-observations').disabled=owner===null;$('load-artifacts').disabled=owner===null;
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
  async function exportRegistry(){
    if(owner===null)return;
    const profiles=[...new Set(registry.map(i=>i.profile))],profile=$('profile').value||(profiles.length===1?profiles[0]:'');
    if(!profile){status('export-message','เลือกโปรไฟล์เกมที่จะส่งออกก่อน','bad');return;}
    const selected=registry.filter(v=>v.profile===profile),items=[],epoch=clock,signal=abort.signal;const button=$('export-registry');button.disabled=true;
    try{
      for(const v of selected){
        status('export-message','ตรวจภาพ '+(items.length+1)+' / '+selected.length);
        const e=await get('/v1/wb/shapes/'+v.id+'/evidence',token,signal),bytes=core.crop(e,v.id,v.crop_sha256);
        const digest=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes)),n=>n.toString(16).padStart(2,'0')).join('');
        if(digest!==v.crop_sha256)throw Error('หลักฐาน checksum ไม่ตรง');
        if(epoch!==clock)return;items.push({...v,crop_png:e.crop_png});
      }
      if(epoch!==clock)return;
      download('registry.json',JSON.stringify({schema:1,source:'cloud_confirmed_registry',retrieved_at:new Date().toISOString(),profile,complete:true,next:null,items},null,2));
      status('export-message','ส่งออก '+items.length+' รูปร่างพร้อมหลักฐานที่ตรวจ hash แล้ว • ยังต้องตรวจข้อมูลกติกา','good');
    }catch(e){if(epoch===clock)status('export-message','ส่งออกไม่สำเร็จ: '+e.message+' (ไม่ส่งออกไฟล์บางส่วน)','bad');}
    finally{if(epoch===clock)button.disabled=false;}
  }
  function renderObservations(){
    $('export-observations').disabled=!observationLoaded;$('review-select').disabled=!observationLoaded;refreshReview();
    const host=$('observation-list');host.replaceChildren();
    if(!observationLoaded){text($('observation-count'),'—');return;}
    text($('observation-count'),observations.length);
    const kinds={};observations.forEach(o=>{const kind=o.payload.provenance==='wb_auto_diagnostic'?'ล็อก Auto':o.payload.provenance==='observed_tray_snapshot'?'tray snapshot':o.kind;kinds[kind]=(kinds[kind]||0)+1;});
    for(const [kind,n]of Object.entries(kinds))host.append(element('p',kind+' · '+n+' หลักฐาน'));
    if(!observations.length)host.append(element('p','ยังไม่มีหลักฐานเกมจริงที่ส่งเข้าคลัง'));
    const latest=observations.slice().sort((a,b)=>b.received_ms-a.received_ms).slice(0,20);
    for(const o of latest){
      const d=element('details');d.append(element('summary',(o.payload.provenance==='wb_auto_diagnostic'?'ล็อก Auto (ไม่ใช่ชุดฝึก)':o.kind)+' · '+new Date(o.received_ms).toLocaleString('th-TH')),element('p',o.profile+' · candidate • ยังไม่ผ่านการตรวจ'),element('pre',JSON.stringify(o.payload,null,2)));
      host.append(d);
    }
  }
  function refreshReview(){
    const sel=$('review-select'),previous=sel.value,profile=$('sim-profile').value;
    sel.replaceChildren(element('option','เลือกหลักฐาน'));sel.firstChild.value='';
    observations.filter(o=>o.profile===profile&&o.payload.provenance!=='wb_auto_diagnostic').forEach(o=>{const opt=element('option',new Date(o.received_ms).toLocaleString('th-TH')+' · '+(o.payload.provenance==='observed_tray_snapshot'?'ภาพถาด':o.kind)+' · '+o.id.slice(0,9)+(reviewDecisions.has(o.id)?' ✓':''));opt.value=o.id;sel.append(opt);});
    if([...sel.options].some(o=>o.value===previous))sel.value=previous;
    renderReview();
  }
  function renderReview(){
    const host=$('review-detail');host.replaceChildren();$('review-evidence').replaceChildren();$('review-attest').checked=false;$('review-accept').disabled=true;$('review-load').disabled=true;reviewGeneration++;reviewRetrieved=new Map();reviewPng=new Map();
    const profile=$('sim-profile').value,o=observations.find(o=>o.id===$('review-select').value&&o.profile===profile);
    const count=[...reviewDecisions.values()].filter(d=>observations.some(o=>o.id===d.id&&o.profile===profile)).length;
    text($('review-count'),count);$('export-decisions').disabled=count===0;
    if(!o)return;
    try{core.expectedEvidence(o);$('review-load').disabled=false;}catch(e){$('review-evidence').append(element('p','ไม่มีตัวอ้างอิงภาพหลักฐานจริงของรายการนี้ • ไม่อนุญาตให้ยืนยัน','bad'));}
    if(o.payload.research){
      const r=o.payload.research,a=r.recommendation;
      if(a)host.append(element('p','WB แนะนำชิ้น '+(a.slot+1)+' แถว '+(a.y+1)+' คอลัมน์ '+(a.x+1)+' · '+(a.matched_observed===null?'ยังไม่ยืนยันผล':a.matched_observed?'ตรงผลที่ตรวจ':'ไม่ตรงผลที่ตรวจ')));
      if(r.score_layout==='score_board_tray')host.append(element('p','หลักฐานคะแนนก่อน/หลัง: แถบคะแนนด้านบน กระดานและถาดด้านล่าง • ไม่ได้ถอดคะแนนอัตโนมัติ • ก่อน '+(r.before_score_pixels_stable?'ภาพนิ่ง':'อาจเคลื่อนไหว')+' / หลัง '+(r.after_score_pixels_stable?'ภาพนิ่ง':'อาจเคลื่อนไหว')));
      if(r.feedback_in_after)host.append(element('p','ภาพ after: ซ้ายสถานะหลังวาง ขวาภาพระหว่างเปลี่ยน (อาจมีคำชม/เอฟเฟกต์)'));
    }
    if(o.payload.provenance==='observed_tray_snapshot'){
      host.append(element('p','ภาพถาดจริง 3 ชิ้นสำหรับตรวจรูปร่างเท่านั้น • ไม่ใช่หลักฐานกติกาหรือการแจกต่อเนื่อง'));
      const pieces=element('div',undefined,'row');for(const m of o.payload.masks){if(m)pieces.append(drawMask(m));else pieces.append(element('p','ยังไม่รู้รูปทรง'));}host.append(pieces);return;
    }
    try{
      const r=core.reviewCandidate(o);host.append(element('p','ตรวจความสอดคล้องของกติกาจำลองเบื้องต้นผ่าน • ยังไม่ยืนยันหลักฐานจากภาพจริง'),element('div'));boardView(host.lastChild,r.board,null,null);
      const pieces=element('div',undefined,'row');r.masks.forEach(m=>pieces.append(drawMask(m)));host.append(pieces,element('p','ลายนิ้วมือการจับภาพ (ไม่ใช่ hash ของ PNG): '+r.capture.join(' / ')));
      if(r.transition){host.append(element('h3','หลังวาง / แนวที่คาดว่าแตก'),element('div'));boardView(host.lastChild,r.transition.placed,null,r.transition);host.append(element('h3','หลังแตกตามข้อมูล candidate'),element('div'));boardView(host.lastChild,r.transition.after,null,null);}
      if(reviewDecisions.has(o.id)){const remove=element('button','ยกเลิกการยืนยัน');remove.type='button';remove.addEventListener('click',()=>{reviewDecisions.delete(o.id);reviewDecisionPng.delete(o.id);refreshReview();});host.append(remove);}
    }catch(e){host.append(element('p','ยังยืนยันรายการนี้ไม่ได้: '+e.message,'bad'));}
  }
  async function loadReviewEvidence(){
    const o=observations.find(o=>o.id===$('review-select').value&&o.profile===$('sim-profile').value);
    const epoch=clock,generation=reviewGeneration,signal=abort.signal,host=$('review-evidence');
    host.replaceChildren();reviewRetrieved=new Map();reviewPng=new Map();$('review-attest').checked=false;$('review-accept').disabled=true;$('review-load').disabled=true;
    try{
      const refs=core.expectedEvidence(o);host.append(element('p','กำลังตรวจ SHA-256 ภาพหลักฐานจริง…'));
      const verified=new Map(),pngs=new Map(),nodes=[];
      for(const ref of refs){
        const e=await get('/v1/wb/observations/'+o.id+'/evidence/'+ref.role,token,signal),bytes=core.observationCrop(e,o,ref.role);
        const hash=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes)),x=>x.toString(16).padStart(2,'0')).join('');
        if(hash!==ref.hash)throw Error('SHA-256 ภาพไม่ตรงหลักฐาน');
        const image=element('img');image.src='data:image/png;base64,'+e.crop_png;image.alt='ภาพ candidate จริง '+ref.role;image.className='crop';
        await image.decode();if(image.naturalWidth!==e.width||image.naturalHeight!==e.height)throw Error('ขนาดภาพหลัง decode ไม่ตรง');
        verified.set(ref.role,hash);pngs.set(hash,e.crop_png);const box=element('div',undefined,'evidence');box.append(element('h3',ref.role+' · ตรวจ hash ตรงกับ candidate'),image,element('code',hash));nodes.push(box);
      }
      if(clock!==epoch||reviewGeneration!==generation)return;host.replaceChildren(...nodes,element('p','ตรวจ byte และ SHA-256 ครบแล้ว • ต้องตรวจด้วยสายตาว่าตรงกับข้อมูลเกมก่อนกดยืนยัน','good'));reviewRetrieved=verified;reviewPng=pngs;
      try{core.reviewCandidate(o);$('review-accept').disabled=false;}catch(e){host.append(element('p','ดูหลักฐานได้ แต่ยังยืนยันกติกาไม่ได้: '+e.message,'bad'));}
    }catch(e){if(clock===epoch&&reviewGeneration===generation){host.replaceChildren(element('p','โหลดหลักฐานไม่ครบหรือไม่ถูกต้อง: '+e.message+' • ยังยืนยันไม่ได้','bad'));reviewRetrieved=new Map();reviewPng=new Map();}}
    finally{if(clock===epoch&&reviewGeneration===generation)$('review-load').disabled=false;}
  }
  function acceptReview(){
    const o=observations.find(o=>o.id===$('review-select').value&&o.profile===$('sim-profile').value);
    try{const d=core.decision(o,$('reviewer').value,$('review-attest').checked,reviewRetrieved);if(d.evidence_sha256.some(h=>!reviewPng.has(h)))throw Error('PNG missing');reviewDecisions.set(d.id,d);reviewDecisionPng.set(d.id,new Map(reviewPng));status('review-message','บันทึกการตรวจไว้ในหน้านี้ • Curator จะตรวจหลักฐานอีกครั้ง','good');refreshReview();}
    catch(e){status('review-message','ต้องระบุผู้ตรวจและยืนยันว่าได้ตรวจภาพจริงก่อน','bad');}
  }
  function exportDecisions(){
    const profile=$('sim-profile').value;
    const ids=new Set(observations.filter(o=>o.profile===profile).map(o=>o.id)),decisions=[...reviewDecisions.values()].filter(d=>ids.has(d.id));
    if(decisions.length){
      const evidence_png=Object.create(null);
      for(const d of decisions)for(const h of d.evidence_sha256){const png=reviewDecisionPng.get(d.id)?.get(h);if(!png){status('review-message','ภาพหลักฐานไม่ครบ • ไม่ส่งออก','bad');return;}evidence_png[h]=png;}
      download('decisions.json',JSON.stringify({schema:1,profile_id:profile,decisions,evidence_png,reviewed_game_over:[]},null,2));
    }
  }
  async function loadObservations(){
    if(owner===null)return;const epoch=clock,signal=abort.signal,button=$('load-observations');
    button.disabled=true;status('observations-message','กำลังโหลดประวัติหลักฐาน…');
    try{
      const seen=new Set(),items=[],ids=new Set();let cursor=null,bytes=0;
      do{
        if(cursor!==null){if(seen.has(cursor))throw Error('cursor ซ้ำ');seen.add(cursor);}
        const p=core.observationPage(await get('/v1/wb/observations'+(cursor?'?after='+encodeURIComponent(cursor):''),token,signal));
        if(p.owner!==owner)throw Error('เจ้าของข้อมูลไม่ตรง');
        for(const i of p.items){
          if(ids.has(i.id))throw Error('หลักฐานซ้ำ');
          const digest=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(i.payload_text))),x=>x.toString(16).padStart(2,'0')).join('');
          if(digest!==i.id)throw Error('หลักฐาน SHA-256 ไม่ตรง');
          ids.add(i.id);bytes+=JSON.stringify(i).length;items.push(i);
        }
        cursor=p.next;if(items.length>4096||bytes>48*1024*1024||seen.size>128)throw Error('เกินขนาดการโหลดประวัติ');
      }while(cursor!==null);
      if(epoch!==clock)return;observations=items;observationLoaded=true;reviewDecisions.clear();reviewDecisionPng.clear();renderObservations();status('observations-message','โหลด '+items.length+' หลักฐาน candidate • ยังไม่ใช้ฝึก','good');
    }catch(e){if(epoch===clock){observations=[];observationLoaded=false;renderObservations();status('observations-message','อ่านประวัติไม่ได้: '+e.message,'bad');}}
    finally{if(epoch===clock)button.disabled=false;}
  }
  async function loadLatest(){
    if(owner===null)return;const epoch=clock,signal=abort.signal,button=$('load-artifacts'),host=$('artifact-latest');button.disabled=true;host.replaceChildren();
    for(const kind of ['models','datasets']){
      try{
        const profile=$('sim-profile').value;
        if(!profile)throw Error('เลือกโปรไฟล์เกมที่ส่วนจำลองก่อน');
        const base='/v1/wb/'+kind+'/'+encodeURIComponent(profile);
        let version;
        if(kind==='models'){version=await get(base+'/latest',token,signal,true);if(!/^[1-9][0-9]{0,17}$/.test(version))throw Error('model pointer schema');}
        else{version=await get(base+'/latest',token,signal,true);if(!/^[a-f0-9]{64}$/.test(version))throw Error('dataset pointer schema');}
        const m=await get(base+'/'+encodeURIComponent(version)+'/manifest.json',token,signal);
        if(epoch!==clock)return;
        const d=element('details');d.open=true;d.append(element('summary',kind+' · '+version),element('p','ข้อมูลจาก pointer บน Cloudflare • หน้านี้ยังไม่ได้ตรวจลายเซ็น'),element('pre',JSON.stringify(m,null,2).slice(0,150000)));host.append(d);
      }catch(e){if(epoch===clock)host.append(element('p',kind+' · '+(e.message==='HTTP 404'?'ยังไม่มีเวอร์ชันเผยแพร่':e.message),'muted'));}
    }
    if(epoch===clock)button.disabled=false;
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
    drawBoard();refreshReview();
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
  function renderArtifactSummary(summary){
    const host=$('artifact-summary');host.replaceChildren();
    if(!summary)return;
    const dl=element('dl');for(const [key,value]of summary.fields){dl.append(element('dt',key),element('dd',value));}host.append(dl);
    if(summary.comparison.length){const t=element('table');t.append(element('caption','Champion / Challenger · ผลจากไฟล์ที่นำเข้า'));const top=element('tr');['ตัวชี้วัด','Champion','Challenger'].forEach(v=>top.append(element('th',v)));t.append(top);for(const row of summary.comparison){const tr=element('tr');[row.metric,row.champion??'—',row.candidate??'—'].forEach(v=>tr.append(element('td',v)));t.append(tr);}host.append(t,element('p','ช่วงความไม่แน่นอนจากไฟล์: '+JSON.stringify(summary.intervals)),element('p','ข้อจำกัด: '+JSON.stringify(summary.limitations)));}
    if(summary.cases.length){
      const label=element('label','เลือก Hard Case ที่บันทึกจริง'),select=element('select');label.append(select);host.append(label);
      summary.cases.forEach((k,i)=>{const opt=element('option',k.id+' · '+k.source);opt.value=String(i);select.append(opt);});
      const detail=element('div');host.append(detail);
      const render=()=>{const k=summary.cases[Number(select.value)];if(!k)return;detail.replaceChildren(element('p','ที่มาที่ไฟล์ระบุ: '+k.source+' · '+String(k.classification??'ไม่มีการจำแนก')),element('div'));boardView(detail.lastChild,k.board,null,null);
        const pieces=element('div',undefined,'row');k.remaining.forEach(m=>pieces.append(drawMask(m)));detail.append(element('p','บล็อกที่เหลือ'),pieces,element('pre',JSON.stringify(k.trace??[],null,2).slice(0,180000)));
      };select.addEventListener('change',render);render();
    }
  }
  function traceRender(){
    const host=$('trace-detail');host.replaceChildren();
    if(!currentTrace){$('trace-nav').hidden=true;return;}
    $('trace-nav').hidden=false;text($('trace-summary'),currentTrace.steps.length+' การวาง • '+currentTrace.visitedNodes+' สถานะ • '+currentTrace.elapsedMs+' ms • '+currentTrace.termination);
    const plan=tracePlanIndex===0?currentTrace:currentTrace.alternatives[tracePlanIndex-1];
    if(!plan)return;
    text($('trace-evaluation'),'ค่าประเมินสถานะ '+plan.evaluation+' (ไม่ใช่คะแนนเกม) · '+(plan.completeBatch?'วางครบชุด':'วางได้บางส่วน')+(currentTrace.provenNoComplete?' • ค้นหาครบทุกทางแล้ว ไม่พบทางวางครบชุด':''));
    const step=plan.steps[traceIndex];$('trace-prev').disabled=traceIndex===0;$('trace-next').disabled=traceIndex+1>=plan.steps.length;
    if(!step){host.append(element('p','ไม่มีการวางใน trace นี้'));return;}
    text($('trace-step'),(traceIndex+1)+' / '+plan.steps.length);
    const row=element('div',undefined,'trace-boards');
    for(const [name,b,clears]of[['ก่อนวาง',step.before,null],['หลังวาง / แนวที่แตก',step.placed,step],['หลังแตก',step.after,null]]){const col=element('div');col.append(element('h3',name),element('div'));boardView(col.lastChild,b,null,clears);row.append(col);}
    host.append(drawMask(step.mask),element('p','ช่อง '+(step.slot+1)+' · ตำแหน่ง ('+step.x+', '+step.y+') · ลบ '+step.removed+' ช่อง'),row);
  }
  async function importArtifact(){
    const file=$('artifact').files[0];if(!file)return;
    currentTrace=null;traceIndex=0;tracePlanIndex=0;artifact=null;$('artifact-preview').textContent='';renderArtifactSummary(null);traceRender();
    try{
      if(file.size>8*1024*1024)throw new Error('ไฟล์ใหญ่กว่า 8 MB');
      const j=JSON.parse(await file.text());artifact=core.inspectArtifact(j);renderArtifactSummary(artifact.summary);
      const candidate=j.search_trace??j.trace??(Array.isArray(j.steps)?j:null);
      if(candidate){
        currentTrace=core.trace(candidate);
        const select=$('trace-plan');select.replaceChildren(element('option','แผนหลัก'));select.firstChild.value='0';
        currentTrace.alternatives.forEach((alt,i)=>{const o=element('option','ทางเลือก '+(i+1)+' · '+alt.steps.length+' การวาง');o.value=String(i+1);select.append(o);});
        traceRender();
      }
      text($('artifact-preview'),JSON.stringify(j,null,2).slice(0,180000));
      status('artifact-message','นำเข้า '+file.name+' • '+artifact.type+' • ตรวจโครงสร้างในเครื่องแล้ว ไม่ใช่การยืนยันจาก Cloudflare', 'good');
    }catch(e){status('artifact-message','อ่านไฟล์ไม่ได้: '+e.message,'bad');artifact=null;currentTrace=null;renderArtifactSummary(null);traceRender();}
    finally{$('artifact').value='';}
  }
  function commandRender(){
    try{const mode=$('mode').value;const params={mode,games:Number($('games').value),seed:Number($('seed').value),maxBatches:Number($('max-batches').value),beam:Number($('beam').value),checkpoint:Number($('checkpoint').value),evalGames:Number($('eval-games').value),resume:$('resume').checked};text($('commands'),core.commands(params));$('copy-command').disabled=false;}
    catch(e){text($('commands'),'ค่าฝึกไม่ถูกต้อง');$('copy-command').disabled=true;}
  }
  $('connect-form').addEventListener('submit',connect);$('disconnect').addEventListener('click',logout);
  $('load-observations').addEventListener('click',loadObservations);
  $('export-observations').addEventListener('click',()=>{if(observationLoaded){
    const profile=$('sim-profile').value;
    if(!profile){status('observations-message','เลือกโปรไฟล์เกมที่ส่วนจำลองก่อน','bad');return;}
    download('raw.json',JSON.stringify({schema:1,source:'cloud_observation_candidates',retrieved_at:new Date().toISOString(),profile,complete:true,next:null,items:observations.filter(o=>o.profile===profile)},null,2));
  }});
  $('load-artifacts').addEventListener('click',loadLatest);
  $('review-select').addEventListener('change',renderReview);
  $('review-load').addEventListener('click',loadReviewEvidence);$('review-accept').addEventListener('click',acceptReview);
  $('export-decisions').addEventListener('click',exportDecisions);
  $('search').addEventListener('input',renderFilters);$('profile').addEventListener('change',renderFilters);$('export-registry').addEventListener('click',exportRegistry);
  $('sim-profile').addEventListener('change',refreshPlayShapes);
  $('paint').addEventListener('click',()=>{paint=!paint;drawBoard();});
  $('undo').addEventListener('click',()=>{if(history.length){const h=history.pop();board=h.board;last=h.last;drawBoard();}});
  $('reset-board').addEventListener('click',()=>{history.push({board:core.validateBoard(board),last});board=Array.from({length:8},()=>Array(8).fill(0));last=null;drawBoard();});
  $('artifact').addEventListener('change',importArtifact);
  $('trace-prev').addEventListener('click',()=>{if(traceIndex>0){traceIndex--;traceRender();}});
  $('trace-next').addEventListener('click',()=>{const plan=tracePlanIndex===0?currentTrace:currentTrace?.alternatives[tracePlanIndex-1];if(plan&&traceIndex+1<plan.steps.length){traceIndex++;traceRender();}});
  $('trace-plan').addEventListener('change',()=>{tracePlanIndex=Number($('trace-plan').value);traceIndex=0;traceRender();});
  $('training-form').addEventListener('input',commandRender);
  $('copy-command').addEventListener('click',async()=>{try{await navigator.clipboard.writeText($('commands').textContent);status('train-message','คัดลอกคำสั่งแล้ว');}catch{status('train-message','เลือกและคัดลอกข้อความคำสั่งด้านบนด้วยตนเอง');}});
  $('export-command').addEventListener('click',()=>{const command=$('commands').textContent;if(!$('copy-command').disabled){const url=URL.createObjectURL(new Blob([command+'\n'],{type:'text/plain'})),a=element('a');a.href=url;a.download='wb-training-commands.txt';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);}});
  renderLibrary();renderObservations();commandRender();drawBoard();traceRender();
}
