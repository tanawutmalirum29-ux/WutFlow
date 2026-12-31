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
    if(visited.size!==cells.length)fail('mask disconnected');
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
    const modes=['replay','observed','statistical'];
    if(!modes.includes(v.mode)||!integer(v.games,1,10000000)||!integer(v.seed,0,2147483647)||!integer(v.maxBatches,1,10000)||!integer(v.beam,1,256)||!integer(v.checkpoint,1,1000000)||!integer(v.evalGames,1,1000000))fail('training settings');
    // Do NOT interpolate file paths or user-supplied shell fragments.
    return [
      'python -m tools.wb.training validate --dataset corpus.json',
      'python -m tools.wb.training train --dataset corpus.json --out run-dir --games '+v.games+' --seed '+v.seed+' --mode '+v.mode+' --max-batches '+v.maxBatches+' --beam '+v.beam+' --checkpoint-every '+v.checkpoint+(v.resume?' --resume':''),
      'python -m tools.wb.training evaluate --dataset corpus.json --candidate run-dir/model.json --out report.json --games '+v.evalGames+' --seed '+(v.seed===2147483647?0:v.seed+1)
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
    if(!a||!Array.isArray(a.steps)||a.steps.length>64||!integer(a.visited_nodes,0,Number.MAX_SAFE_INTEGER)||typeof a.elapsed_ms!=='number'||!Number.isFinite(a.elapsed_ms)||a.elapsed_ms<0||!['EXHAUSTED','TIME_BUDGET','NODE_BUDGET','CANCELLED'].includes(a.termination)||typeof a.complete_batch!=='boolean')fail('search trace schema');
    let prev=null;
    const steps=a.steps.map(s=>{
      if(!s||!integer(s.slot,0,63))fail('trace slot');
      const before=fromHex(s.before);
      if(prev!==null&&prev!==s.before.toLowerCase())fail('trace chain');
      const t=place(before,s.mask,s.x,s.y);
      const rows=t.rows.reduce((n,i)=>n|(1<<i),0),cols=t.columns.reduce((n,i)=>n|(1<<i),0),removed=t.placed.flat().reduce((n,c)=>n+c,0)-t.after.flat().reduce((n,c)=>n+c,0);
      if(toHex(t.placed)!==s.placed?.toLowerCase()||toHex(t.after)!==s.after?.toLowerCase()||s.cleared_rows_mask!==rows||s.cleared_cols_mask!==cols||s.removed_cells!==removed)fail('trace result mismatch');
      prev=toHex(t.after);
      return {...t,slot:s.slot,x:s.x,y:s.y,mask:s.mask,removed};
    });
    return {steps,visitedNodes:a.visited_nodes,elapsedMs:a.elapsed_ms,termination:a.termination,completeBatch:a.complete_batch};
  }
  function inspectArtifact(a){
    if(!a||typeof a!=='object'||Array.isArray(a))fail('JSON object required');
    // Source flags in an uploaded file are claims, not independent verification.
    const type=typeof a.artifact_type==='string'?a.artifact_type:typeof a.type==='string'?a.type:null;
    const schema=a.schema??a.schema_version;
    if(schema!==1)fail('unsupported schema');
    const bounded=(s)=>typeof s==='string'&&s.length>0&&s.length<=100;
    return {type:bounded(type)?type:'WB JSON artifact',schema,source:bounded(a.source)?a.source:null,
      keys:Object.keys(a).slice(0,40),payload:a};
  }
  return {mask,validateBoard,place,shapeRecord,page,library,crop,commands,inspectArtifact,trace,toHex,fromHex};
}
