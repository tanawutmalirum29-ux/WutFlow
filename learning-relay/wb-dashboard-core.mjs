// Shared, deterministic dashboard functions. Never treats a user import as Cloud evidence.
export function wbDashboardCore(){
  const hash=/^[a-f0-9]{64}$/; const isHash=v=>typeof v==='string'&&hash.test(v);
  const integer=(n,min,max)=>Number.isInteger(n)&&n>=min&&n<=max;
  const fail=(m)=>{throw new Error(m);};
  function mask(value){
    if(typeof value!=='string'||!value.length||value.length>71)fail('mask');
    const rows=value.split('/');
    const h=rows.length,w=rows[0].length;
    if(!integer(h,1,8)||!integer(w,1,8)||rows.some(r=>r.length!==w||!/^[01]+$/.test(r)))fail('mask');
    const cells=[];
    rows.forEach((row,y)=>[...row].forEach((v,x)=>{if(v==='1')cells.push([x,y]);}));
    if(!cells.length||!rows[0].includes('1')||!rows[h-1].includes('1')||!rows.some(r=>r[0]==='1')||!rows.some(r=>r[w-1]==='1'))fail('mask bounds');
    const occupied=new Set(cells.map(([x,y])=>x+','+y)),visited=new Set(),q=[cells[0]];
    while(q.length){const [x,y]=q.pop(),k=x+','+y;if(visited.has(k)||!occupied.has(k))continue;visited.add(k);q.push([x-1,y],[x+1,y],[x,y-1],[x,y+1]);}
    if(visited.size!==cells.length&&!['01/10','100/010/001','001/010/100'].includes(value))fail('mask disconnected');
    return {mask:value,w,h,cells};
  }
  function validateBoard(v){
    if(!Array.isArray(v)||v.length!==8||v.some(r=>!Array.isArray(r)||r.length!==8||r.some(c=>c!==0&&c!==1)))fail('board');
    return v.map(r=>r.slice());
  }
  function place(board,shape,x,y){
    const b=validateBoard(board),m=mask(shape);
    if(!integer(x,0,7)||!integer(y,0,7)||x+m.w>8||y+m.h>8||m.cells.some(([dx,dy])=>b[y+dy][x+dx]!==0))fail('illegal placement');
    m.cells.forEach(([dx,dy])=>b[y+dy][x+dx]=1);
    const rows=[],columns=[];
    for(let i=0;i<8;i++){if(b[i].every(c=>c===1))rows.push(i);if(b.every(r=>r[i]===1))columns.push(i);}
    const after=b.map((r,y2)=>r.map((c,x2)=>rows.includes(y2)||columns.includes(x2)?0:c));
    return {before:validateBoard(board),placed:b,rows,columns,after};
  }
  function shapeRecord(v){
    if(!v||typeof v!=='object'||!isHash(v.id)||typeof v.profile!=='string'||v.profile.length<1||v.profile.length>200||!isHash(v.crop_sha256)||!Number.isSafeInteger(v.confirmed_ms)||v.confirmed_ms<1||v.status!=='confirmed'||v.provenance!=='owner_confirmed'||v.verified!==false)fail('shape record');
    mask(v.mask);
    return {id:v.id,profile:v.profile,mask:v.mask,crop_sha256:v.crop_sha256,confirmed_ms:v.confirmed_ms,status:v.status,provenance:v.provenance,verified:false};
  }
  function page(v){
    if(v?.schema!==1||typeof v.owner!=='string'||!Array.isArray(v.items)||v.items.length>256||!(v.next===null||isHash(v.next)))fail('registry page');
    const items=v.items.map(shapeRecord);
    if(new Set(items.map(i=>i.id)).size!==items.length)fail('duplicate id');
    return {owner:v.owner,items,next:v.next};
  }
  function library(items){
    if(items.length>256||new Set(items.map(i=>i.id)).size!==items.length)fail('registry duplicate/limit');
    if(new Set(items.map(i=>i.profile+'\0'+i.mask)).size!==items.length)fail('registry duplicate mask');
    return items;
  }
  function crop(e,id,expected){
    if(e?.schema!==1||e.id!==id||e.crop_sha256!==expected||typeof e.crop_png!=='string'||e.crop_png.length>65536||!/^[a-zA-Z0-9+/]*={0,2}$/.test(e.crop_png)||e.crop_png.length%4!==0)fail('evidence');
    const bytes=Uint8Array.from(atob(e.crop_png),c=>c.charCodeAt(0));
    if(bytes.length<45||bytes.length>49152||![137,80,78,71,13,10,26,10].every((n,i)=>bytes[i]===n))fail('evidence png');
    const d=new DataView(bytes.buffer);
    const w=d.getUint32(16),h=d.getUint32(20);
    if(!integer(w,1,1024)||!integer(h,1,1024))fail('evidence dimensions');
    return bytes;
  }
  function commands(v){
    const modes=['replay','observed','statistical','solvable-conditioned'];
    if(!modes.includes(v.mode)||!integer(v.games,1,10000000)||!integer(v.seed,0,2147483647)||!integer(v.maxBatches,1,1000)||!integer(v.beam,1,512)||!integer(v.checkpoint,1,1000000)||!integer(v.evalGames,1,1000000))fail('training settings');
    // Do NOT interpolate file paths or user-supplied shell fragments.
    return [
      '# ใช้ registry.json, raw.json และ decisions.json ที่ตรวจหลักฐานจริง',
      'python -m tools.wb.training curate-observations --raw raw.json --decisions decisions.json --profile "$WB_PROFILE" --out observations.json',
      'python -m tools.wb.training build-dataset --registry registry.json --observations observations.json --profile "$WB_PROFILE" --out corpus.json',
      ...(v.mode==='solvable-conditioned'?[
        '# สมมติฐานเจ้าของเกม: แจกชุดที่พิสูจน์ทางวางครบเท่านั้น; ยังไม่ใช่ RNG ที่ตรวจจริง',
        'python -m tools.wb.training explore --dataset corpus.json --mode solvable-conditioned --games 10',
        'python -m tools.wb.training generate-hardcases --dataset corpus.json --out research-hardcases.json --games 20 --max-cases 100'
      ]:[]),
      'python -m tools.wb.training validate --dataset corpus.json',
      'python -m tools.wb.training train --dataset corpus.json --out run-dir --games '+v.games+' --seed '+v.seed+' --mode '+v.mode+' --max-batches '+v.maxBatches+' --beam '+v.beam+' --checkpoint-every '+v.checkpoint+' --eval-games '+v.evalGames+(v.resume?' --resume':''),
      'python -m tools.wb.training evaluate --dataset corpus.json --candidate run-dir/model.json --out report.json --mode observed --games '+v.evalGames+' --seed '+(v.seed===2147483647?0:v.seed+1)
    ].join('\n');
  }
  function fromHex(s){
    if(typeof s!=='string'||!/^[0-9a-f]{16}$/i.test(s))fail('bitboard');
    const bits=BigInt('0x'+s);
    return Array.from({length:8},(_,y)=>Array.from({length:8},(_,x)=>Number((bits>>BigInt(y*8+x))&1n)));
  }
  function toHex(board){
    const b=validateBoard(board);let bits=0n;
    b.forEach((r,y)=>r.forEach((c,x)=>{if(c)bits|=1n<<BigInt(y*8+x);}));
    return bits.toString(16).padStart(16,'0');
  }
  function trace(a){
    if(!a||a.schema_version!==1||a.source!=='solver_search_trace'||!Array.isArray(a.steps)||a.steps.length>3||!integer(a.visited_nodes,0,Number.MAX_SAFE_INTEGER)||typeof a.elapsed_ms!=='number'||!Number.isFinite(a.elapsed_ms)||a.elapsed_ms<0||!['EXHAUSTED','EMPTY_GOAL','TIME_BUDGET','NODE_BUDGET','CANCELLED'].includes(a.termination)||typeof a.complete_batch!=='boolean'||!integer(a.requested_pieces,0,3)||a.completed!==a.steps.length||a.completed>a.requested_pieces||a.complete_batch!==(a.completed===a.requested_pieces)||!Number.isSafeInteger(a.evaluation)||typeof a.proven_no_complete_batch!=='boolean'||a.proven_no_complete_batch&&(a.complete_batch||a.termination!=='EXHAUSTED')||!Array.isArray(a.alternatives)||a.alternatives.length>16)fail('search trace schema');
    const start=a.steps[0]?.before?.toLowerCase();
    function parsePlan(plan){
      if(!plan||!Array.isArray(plan.steps)||plan.steps.length>a.requested_pieces||!Number.isSafeInteger(plan.evaluation))fail('trace plan');
      let prev=null;const slots=new Set();
      const steps=plan.steps.map((s,index)=>{
        if(!s||!integer(s.slot,0,2)||slots.has(s.slot))fail('trace slot');
        slots.add(s.slot);
        const before=fromHex(s.before);
        if((index===0&&start&&start!==s.before.toLowerCase())||(prev!==null&&prev!==s.before.toLowerCase()))fail('trace chain');
        const t=place(before,s.mask,s.x,s.y);
        const rows=t.rows.reduce((n,i)=>n|(1<<i),0),cols=t.columns.reduce((n,i)=>n|(1<<i),0),removed=t.placed.flat().reduce((n,c)=>n+c,0)-t.after.flat().reduce((n,c)=>n+c,0);
        if(toHex(t.placed)!==s.placed?.toLowerCase()||toHex(t.after)!==s.after?.toLowerCase()||s.cleared_rows_mask!==rows||s.cleared_cols_mask!==cols||s.removed_cells!==removed)fail('trace result mismatch');
        prev=toHex(t.after);
        return {...t,slot:s.slot,x:s.x,y:s.y,mask:s.mask,removed};
      });
      return {steps,evaluation:plan.evaluation,completeBatch:steps.length===a.requested_pieces};
    }
    const primary=parsePlan(a),alternatives=a.alternatives.map(parsePlan);
    return {...primary,alternatives,visitedNodes:a.visited_nodes,elapsedMs:a.elapsed_ms,termination:a.termination,provenNoComplete:a.proven_no_complete_batch,requested:a.requested_pieces};
  }
  function observationPage(v){
    if(v?.schema!==1||typeof v.owner!=='string'||!Array.isArray(v.items)||v.items.length>32||!(v.next===null||isHash(v.next)))fail('observation page');
    const items=v.items.map(i=>{
      if(!i||!isHash(i.id)||typeof i.kind!=='string'||i.kind.length>80||typeof i.profile!=='string'||i.profile.length<1||i.profile.length>200||!Number.isSafeInteger(i.received_ms)||i.received_ms<1||i.review_status!=='candidate'||i.verified!==false||!i.payload||typeof i.payload!=='object'||Array.isArray(i.payload)||typeof i.payload_text!=='string'||i.payload_text.length>4096)fail('observation record');
      const parsed=JSON.parse(i.payload_text);if(!parsed||typeof parsed!=='object'||Array.isArray(parsed))fail('observation payload mismatch');
      return {id:i.id,kind:i.kind,profile:i.profile,received_ms:i.received_ms,review_status:'candidate',verified:false,payload:parsed,payload_text:i.payload_text};
    });
    if(new Set(items.map(i=>i.id)).size!==items.length)fail('observation duplicate');
    return {owner:v.owner,items,next:v.next};
  }
  function expectedEvidence(o){
    const p=o?.payload;
    if(!p||o.review_status!=='candidate'||o.verified!==false)fail('observation candidate');
    if(p.provenance==='wb_auto_diagnostic')fail('device diagnostic is not image evidence');
    const expected=o.kind==='transition'||o.kind==='discrepancy'?['before','after']:o.kind==='batch'?['capture']:o.kind==='game_over'?['capture','ui']:[];
    if(!expected.length||expected.some(role=>!isHash(p[role+'_evidence_sha256'])))fail('no explicit crop evidence reference');
    return expected.map(role=>({role,hash:p[role+'_evidence_sha256']}));
  }
  function observationCrop(e,o,role){
    const expected=expectedEvidence(o).find(ref=>ref.role===role);
    if(!expected||e?.schema!==1||e.id!==o.id||e.role!==role||e.review_status!=='candidate'||e.verified!==false||e.crop_sha256!==expected.hash||!integer(e.bytes,45,65536)||!integer(e.width,8,768)||!integer(e.height,8,768)||typeof e.crop_png!=='string'||e.crop_png.length>87384||e.crop_png.length%4!==0||!/^[A-Za-z0-9+/]*={0,2}$/.test(e.crop_png))fail('observation crop schema');
    const bytes=Uint8Array.from(atob(e.crop_png),c=>c.charCodeAt(0));if(bytes.length!==e.bytes||![137,80,78,71,13,10,26,10].every((b,i)=>bytes[i]===b))fail('observation crop bytes');
    const d=new DataView(bytes.buffer);if(d.getUint32(8)!==13||String.fromCharCode(...bytes.slice(12,16))!=='IHDR'||d.getUint32(16)!==e.width||d.getUint32(20)!==e.height)fail('observation crop dimensions');
    return bytes;
  }
  function reviewCandidate(o){
    if(!o||o.review_status!=='candidate'||o.verified!==false||!o.payload||o.payload.profile_id!==o.profile||o.payload.source!=='real')fail('candidate provenance');
    const p=o.payload;
    if(p.provenance==='wb_auto_diagnostic')fail('device diagnostic is not training evidence');
    if(o.kind==='batch'){
      if(p.provenance!=='observed_full_tray'||!isHash(p.capture_sha256)||typeof p.session_id!=='string'||!Array.isArray(p.masks)||p.masks.length!==3)fail('batch candidate');
      p.masks.forEach(mask);
      return {capture:[p.capture_sha256],board:fromHex(p.board),masks:p.masks,transition:null};
    }
    if(o.kind==='transition'){
      if(p.provenance!=='inferred_unique_rule_match'||!isHash(p.before_capture_sha256)||!isHash(p.after_capture_sha256)||typeof p.session_id!=='string'||!integer(p.slot,0,2)||!Array.isArray(p.before_tray)||p.before_tray.length!==3||!Array.isArray(p.after_tray)||p.after_tray.length!==3||p.before_tray[p.slot]!==p.mask)fail('transition candidate');
      p.before_tray.filter(v=>v!==null).forEach(mask);p.after_tray.filter(v=>v!==null).forEach(mask);
      const b=fromHex(p.before),t=place(b,p.mask,p.x,p.y);
      const rows=t.rows.reduce((n,i)=>n|(1<<i),0),cols=t.columns.reduce((n,i)=>n|(1<<i),0);
      if(toHex(t.after)!==p.after||rows!==p.candidate_cleared_rows_mask||cols!==p.candidate_cleared_cols_mask||p.row_count!==t.rows.length||p.col_count!==t.columns.length||p.candidate_after_placement&&toHex(t.placed)!==p.candidate_after_placement)fail('transition hypothesis does not replay');
      return {capture:[p.before_capture_sha256,p.after_capture_sha256],board:b,masks:p.before_tray.filter(v=>v!==null),transition:t};
    }
    if(o.kind==='game_over'){
      if(p.provenance!=='observed_game_over'||p.ui_proof_type!=='verified_template'||!isHash(p.capture_sha256)||!isHash(p.ui_template_sha256)||!isHash(p.ui_region_sha256)||p.candidate_has_legal_move!==false||!Array.isArray(p.remaining_masks)||!integer(p.remaining_masks.length,1,3))fail('game-over candidate');
      const b=fromHex(p.board);for(const m of p.remaining_masks){const spec=mask(m);for(let y=0;y<=8-spec.h;y++)for(let x=0;x<=8-spec.w;x++)if(spec.cells.every(([dx,dy])=>b[y+dy][x+dx]===0))fail('candidate still has legal placement');}
      return {capture:[p.capture_sha256],board:b,masks:p.remaining_masks,transition:null};
    }
    fail('unknown candidate kind');
  }
  function decision(o,reviewer,attested,retrieved){
    if(attested!==true||typeof reviewer!=='string'||!reviewer.trim()||reviewer.length>100||/[\x00-\x1f\x7f]/u.test(reviewer))fail('review attestation');
    const r=reviewCandidate(o),refs=expectedEvidence(o);
    if(!(retrieved instanceof Map)||refs.some(ref=>retrieved.get(ref.role)!==ref.hash))fail('visible crops not retrieved');
    return {id:o.id,decision:'verified',attestation:'actual_visible_evidence_reviewed',reviewer:reviewer.trim(),capture_sha256:r.capture,evidence_sha256:refs.map(ref=>ref.hash)};
  }
  function finite(v){return typeof v==='number'&&Number.isFinite(v)?v:null;}
  function importSummary(a){
    const fields=[];
    const add=(k,v)=>{if(typeof v==='string'&&v.length<=256||typeof v==='boolean'||finite(v)!==null)fields.push([k,v]);};
    add('ที่มาที่ไฟล์ระบุ',a.source);
    if(typeof a.model_id==='string'&&typeof a.model_type==='string'){
      add('Model ID',a.model_id);add('ชนิด',a.model_type);add('เวอร์ชัน',a.model_version);add('โปรไฟล์',a.profile_id);add('ต้องอนุมัติก่อนใช้',a.approval_required);add('ไม่พร้อมติดตั้ง',a.not_installable);add('ช่วง runtime ต่ำสุด',a.runtime_min);add('ช่วง runtime สูงสุด',a.runtime_max);add('ชุดฝึก SHA-256',a.dataset_sha256);add('กติกา SHA-256',a.rule_sha256);add('รูปร่าง SHA-256',a.registry_sha256);add('weights SHA-256',a.weights_sha256);add('คู่ฝึกจริงจากไฟล์',a.training_completed_pairs);add('เกมจำลองจากไฟล์',a.training_simulated_episodes);
    }
    if(a.champion&&a.candidate){
      add('โหมด',a.mode);add('คู่ทดสอบ',a.pairs);add('เกมจำลอง',a.simulated_episodes);add('เกมจริงต้นทาง',a.source_session_count);
      add('Candidate ชนะ',a.wins);add('เสมอ',a.ties);add('แพ้',a.losses);add('ผลต่างจำนวนวางเฉลี่ย (paired)',a.paired_mean_placements_delta);
      const metrics=['episodes','mean_placements','median_placements','p10_placements','mean_rows_cleared','mean_columns_cleared','completed_batch_rate','nonterminal_at_replay_or_budget_end','mean_cpu_wall_ms'];
      const comparison=metrics.map(k=>({metric:k,champion:finite(a.champion[k]),candidate:finite(a.candidate[k])})).filter(r=>r.champion!==null||r.candidate!==null);
      return {fields,comparison,intervals:{conditional:a.conditional_seed_95_normal_interval??null,session:a.source_session_95_normal_interval??null},limitations:a.limitations??null,cases:[]};
    }
    let cases=[];
    if(Array.isArray(a.cases)){
      if(a.cases.length>10000)fail('hard cases limit');
      cases=a.cases.map(k=>{
        if(!k||typeof k.hard_case_id!=='string'||k.hard_case_id.length>200||typeof k.source!=='string'||!Array.isArray(k.masks)||k.masks.length>3||!Array.isArray(k.remaining)||k.remaining.length>3)fail('hard case');
        const board=fromHex(k.board);k.masks.forEach(mask);k.remaining.forEach(mask);
        return {id:k.hard_case_id,source:k.source,board,masks:k.masks,remaining:k.remaining,placements:k.placements,classification:k.classification,sequence:k.sequence,trace:k.trace};
      });
      add('สถานการณ์ที่บันทึกในไฟล์',cases.length);
    }
    if(a.rule_profile&&Array.isArray(a.sessions)){add('สถานะกติกาที่ไฟล์ระบุ',a.rule_profile.status);add('จำนวน session ในไฟล์',a.sessions.length);}
    if(a.training_ready===true||a.training_ready===false)add('Validator รายงานพร้อมฝึก',a.training_ready);
    return {fields,comparison:[],intervals:null,limitations:null,cases};
  }
  function inspectArtifact(a){
    if(!a||typeof a!=='object'||Array.isArray(a))fail('JSON object required');
    // Source flags in an uploaded file are claims, not independent verification.
    const type=typeof a.artifact_type==='string'?a.artifact_type:typeof a.type==='string'?a.type:null;
    const schema=a.schema??a.schema_version;
    if(schema!==1)fail('unsupported schema');
    const bounded=(s)=>typeof s==='string'&&s.length>0&&s.length<=100;
    return {type:bounded(type)?type:'WB JSON artifact',schema,source:bounded(a.source)?a.source:null,
      keys:Object.keys(a).slice(0,40),payload:a,summary:importSummary(a)};
  }
  return {mask,validateBoard,place,shapeRecord,page,library,crop,commands,inspectArtifact,trace,toHex,fromHex,observationPage,importSummary,reviewCandidate,decision,expectedEvidence,observationCrop};
}
