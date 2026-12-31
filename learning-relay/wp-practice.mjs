// The only WP extension to an existing screen trace. No new endpoint or auth.
// Check the same wire representation on intake and in offline review.
const uuid=/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/;
const hash=/^[a-f0-9]{64}$/;
const effects=['LAUNCH','DRAG','TRANSFER','REBOUND','FOLLOW','SIDE','RESIDUAL'];
const id=x=>x==='original'||uuid.test(x);
const count=n=>Number.isSafeInteger(n)&&n>=0;
const vector=(a,n)=>Array.isArray(a)&&a.length===n&&a.every(Number.isFinite);
function check(ok){if(!ok)throw Error('invalid WP training report');}
function fields(o,required,optional=''){
  const keys=required.split(' '), allowed=new Set([...keys,...optional.split(' ')]);
  check(o&&typeof o==='object'&&!Array.isArray(o)&&keys.every(k=>Object.hasOwn(o,k))&&Object.keys(o).every(k=>allowed.has(k)));
}
function model(m){
  fields(m,'schema game_id version coefficients');
  check(m.schema===1&&m.game_id==='pool'&&/^\d{1,5}\.\d{1,5}\.\d{1,5}$/.test(m.version)&&vector(m.coefficients,5));
  const ranges=[[1,3],[.25,1.2],[.5,1],[.65,1],[0,.25]];
  check(m.coefficients.every((x,i)=>x>=ranges[i][0]&&x<=ranges[i][1]));
}
function version(v){
  fields(v,'id model','parent tune');
  check(id(v.id)&&(!v.parent||id(v.parent))&&(!v.tune||vector(v.tune,4)));
  if(v.tune)check(v.tune[0]>=.8&&v.tune[0]<=1.2&&v.tune[1]>=.7&&v.tune[1]<=1.3&&Math.abs(v.tune[2])<=.6&&Math.abs(v.tune[3])<=.05);
  model(v.model);
}
function stats(s){
  check(s&&Object.keys(s).every(k=>['attempts','pairs','log_e','log_loss','sum_h','mean_h','net_success','error_delta_h'].includes(k)
    &&Number.isFinite(s[k])));
}
function placement(p){
  fields(p,'height cap balls');
  check(count(p.height)&&count(p.cap)&&p.cap<=100&&Array.isArray(p.balls)&&p.balls.length>=1&&p.balls.length<=16);
  p.balls.forEach(a=>check(vector(a,4)));
}
function decision(d){
  check(['SHADOW_LOSS','UNSAFE_FORECAST','UNSAFE_SHOT','LIVE_LOSS','LIVE_GAIN'].includes(d.reason));
  stats(d.shadow);stats(d.live);
}
export function validateTraining(data){
  const t=data.training;
  check(t&&new TextEncoder().encode(JSON.stringify(t)).length<=94*1024);
  fields(t,'schema game_id session_id role shots usable generation winner checkpoint checkpoint_bytes checkpoint_sha256 transitions controllers history examples omitted_history omitted_examples');
  check(data.source==='screen'&&data.video_clock==='surface_elapsed'&&data.capture_settings?.learning_role==='TRAIN'
    &&data.capture_settings?.lab?.untimed===true&&t.schema===1&&t.game_id==='pool'&&t.role==='TRAIN'
    &&uuid.test(t.session_id)&&t.session_id===data.session_id&&id(t.winner));
  check([t.shots,t.usable,t.generation,t.transitions,t.omitted_examples,t.omitted_history].every(count)&&t.usable<=t.shots);
  check(typeof t.checkpoint==='string'&&t.checkpoint_bytes<=72*1024&&new TextEncoder().encode(t.checkpoint).length===t.checkpoint_bytes&&hash.test(t.checkpoint_sha256));
  const c=JSON.parse(t.checkpoint);
  fields(c,'schema session_id run group original elapsed_ms duration_ms drill cap winner shadow live paired shots lessons generation rejected rows fresh shadow_next criteria curriculum',
    'candidate previous first decision comparison');
  check(c.schema===1&&uuid.test(c.run)&&uuid.test(c.group)&&c.session_id===t.session_id&&c.winner.id===t.winner&&c.generation===t.generation);
  check([c.elapsed_ms,c.duration_ms,c.cap,c.shots,c.lessons,c.rejected,c.fresh].every(count)&&c.cap<=100&&c.shots>=t.shots);
  check(['GAME','AUTO','DIRECT','CUT','BANK','SPIN'].includes(c.drill)&&typeof c.paired==='boolean'&&typeof c.shadow_next==='boolean');
  model(c.original);version(c.winner);stats(c.shadow);stats(c.live);
  if(c.previous)version(c.previous);
  if(c.candidate){version(c.candidate);check(c.candidate.parent===c.winner.id);}
  if(c.paired)check(c.candidate);
  if(c.first){
    fields(c.first,'shooter error success layout placement shot_id');
    check(c.paired&&c.first.shooter===c.winner.id&&uuid.test(c.first.shot_id)&&Number.isFinite(c.first.error)&&typeof c.first.success==='boolean');
    placement(c.first.placement);
    const l=c.first.layout;
    fields(l,'drill cue target cue_only level spin tolerance_h','pocket');
    check(['DIRECT','CUT','BANK','SPIN'].includes(l.drill)&&vector(l.cue,2)&&vector(l.target,2)&&vector(l.spin,2)
      &&typeof l.cue_only==='boolean'&&count(l.level)&&l.tolerance_h>0&&l.tolerance_h<=.01&&(!('pocket' in l)||count(l.pocket)));
  }
  if(c.decision){fields(c.decision,'event reason shot trial shadow live');check(['PROMOTE','ROLLBACK'].includes(c.decision.event)&&count(c.decision.shot));version(c.decision.trial);decision(c.decision);}
  fields(c.criteria,'schema min_fit min_pairs gain_h clip_h success_h bet alpha coverage max_regression_h max_success_drop tolerance_h allow_fouls allow_scratches');
  check(Object.values(c.criteria).every(Number.isFinite));
  check(Array.isArray(c.rows)&&c.rows.length<=64);
  for(const r of c.rows){
    fields(r,'role partition group fingerprint signals');
    check(r.role==='TRAIN'&&r.partition==='FIT'&&uuid.test(r.group)&&hash.test(r.fingerprint));
    for(const [key,a] of Object.entries(r.signals))check(effects.includes(key)&&vector(a,2));
  }
  for(const [key,x] of Object.entries(c.curriculum)){
    if(key==='seen'){check(count(x));continue;}
    check(/^(ชนตรง|ชนเฉียง|ชนต่อ|หลายขอบ|ชิ่ง|สปินผสม|สปินขวา|สปินซ้าย|สปินบน|สปินล่าง)\/[0-5]$/.test(key));
    fields(x,'groups error since','current');
    check(count(x.groups)&&count(x.since)&&Number.isFinite(x.error)&&(!('current' in x)||typeof x.current==='boolean'));
  }
  if(c.comparison){
    const r=c.comparison;
    fields(r,'schema control scope n used wall_ns heap_delta_bytes batch_sha256 '+effects.join(' '),'cpu_ns');
    check(r.schema===1&&r.control===false&&r.scope==='WITHIN_TRAIN'&&hash.test(r.batch_sha256)&&count(r.n)
      &&count(r.wall_ns)&&Number.isFinite(r.heap_delta_bytes)&&(!('cpu_ns' in r)||count(r.cpu_ns)));
    for(const [k,v] of Object.entries(r.used))check(effects.includes(k)&&count(v));
    for(const name of effects){
      const e=r[name];
      fields(e,'samples groups goal unit status','holdout holdout_n fits TINY_n LINEAR_n QUADRATIC_n');
      check(count(e.samples)&&count(e.groups)&&Number.isFinite(e.goal)&&['','H','H/s','H/s²'].includes(e.unit)
        &&['DEVELOPMENT','INSUFFICIENT'].includes(e.status)&&(!e.holdout||e.holdout==='LAST_FOUR'));
      for(const key of ['holdout_n','TINY_n','LINEAR_n','QUADRATIC_n'])if(key in e)check(count(e[key]));
      for(const f of e.fits??[]){
        fields(f,'family n mae p95 wall_ns heap_delta_bytes weight_bytes weights','cpu_ns');
        check(vector(f.weights,({LINEAR:2,QUADRATIC:3,TINY:13})[f.family]));
        check(Object.entries(f).every(([k,v])=>k==='family'||k==='weights'||Number.isFinite(v)));
      }
    }
  }
  check(Array.isArray(t.history)&&t.history.length<=16&&t.history.length+t.omitted_history===t.transitions&&t.history.length>0);
  for(const h of t.history){
    fields(h,'at event winner shadow_n live_n','trial parent weights tune decision');
    check(['START','CREATE','PAIRED','PROMOTE','ROLLBACK'].includes(h.event)&&id(h.winner)&&[h.at,h.shadow_n,h.live_n].every(count));
    if(h.trial)check(uuid.test(h.trial)&&h.parent===h.winner&&vector(h.weights,5)&&vector(h.tune,4));
    if(h.decision){fields(h.decision,'reason trial shadow live');check(uuid.test(h.decision.trial));decision(h.decision);}
  }
  check(Array.isArray(t.controllers)&&t.controllers.length<=16&&(!t.shots||t.controllers.length>0));
  check(new Set(t.controllers.map(v=>v.id)).size===t.controllers.length);
  check(t.controllers.reduce((n,v)=>n+v.shots,0)<=t.shots);
  for(const v of t.controllers){
    fields(v,'id shots','success_n success foul_n foul scratch_n scratch total_h measured');
    check(id(v.id)&&count(v.shots)&&v.shots>0&&Object.entries(v).every(([k,x])=>k==='id'||Number.isFinite(x)));
  }
  check(Array.isArray(t.examples)&&t.examples.length<=10&&t.examples.length+t.omitted_examples===t.shots);
  check(new Set(t.examples.map(x=>x.shot_id)).size===t.examples.length);
  for(const x of t.examples){
    fields(x,'t_ms shot_id shooter partition placement target_pct goal_deg spin_target cue_stop unsafe',
      'trial paired_with candidate_stop baseline_stop candidate_id candidate_scratch measured_pct actual_stop error_h candidate_error_h actual_object_stop success foul scratch observed_pocket power_delta_pp angle_delta_deg spin');
    check(count(x.t_ms)&&uuid.test(x.shot_id)&&id(x.shooter)&&['FIT','SHADOW','PAIR'].includes(x.partition));
    placement(x.placement);
    for(const key of ['trial','paired_with','candidate_id'])if(key in x)check(id(x[key]));
    for(const key of ['cue_stop','candidate_stop','baseline_stop','spin_target','spin','actual_stop','actual_object_stop'])if(key in x)check(vector(x[key],2));
    for(const key of ['target_pct','goal_deg','measured_pct','error_h','candidate_error_h','observed_pocket','power_delta_pp','angle_delta_deg'])if(key in x)check(Number.isFinite(x[key]));
    for(const key of ['unsafe','candidate_scratch','success','foul','scratch'])if(x[key]!=null)check(typeof x[key]==='boolean');
  }
  return t;
}
