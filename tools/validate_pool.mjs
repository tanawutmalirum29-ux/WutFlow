import {createHash} from 'node:crypto';
import {validateAim,validateAimDrill,validateTraining,validatePracticeVersion} from '../learning-relay/wp-practice.mjs';
// Pool records have a closed vocabulary. A confirmed crop, arbitrary metadata,
// credentials or encoded video can never become a numeric pool batch.
// Opted-in screen clips are separate MP4 files with unlabelled frame data.
const version = /^\d{1,5}\.\d{1,5}\.\d{1,5}$/;
const uuid = /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/;
const colors = new Set([0x925b38,0x137f8a,0x101119,0xfafafa,0xf7d12a,0x274abb,
  0xd42c37,0x803798,0xfa8124,0x249454,0x832e23,0x202020,0xffffff]);
function check(ok) { if (!ok) throw Error('invalid pool batch'); }
function fields(o,required,optional='') {
  check(o && typeof o==='object' && !Array.isArray(o));
  const keys=required.split(' '), allowed=new Set([...keys,...optional.split(' ').filter(Boolean)]);
  check(keys.every(k=>Object.hasOwn(o,k)) && Object.keys(o).every(k=>allowed.has(k)));
}
function array(a,min,max=min) { check(Array.isArray(a) && a.length>=min && a.length<=max); return a; }
function num(n,min=0,max=1) { check(Number.isFinite(n) && n>=min && n<=max); }
function int(n,min,max) { check(Number.isSafeInteger(n)); num(n,min,max); }
function numbers(a,size,min=0,max=1) { array(a,size).forEach(n=>num(n,min,max)); }
function optional(o,names,min,max) {
  for (const key of names.split(' ')) if (Object.hasOwn(o,key)) num(o[key],min,max);
}
function point(p) { numbers(p,2,-.12,1.12); }
function labSettings(s) {
  fields(s,'mode cap explore limit group spin depth','fixed untimed');
  if ('untimed' in s) check(s.untimed===true && s.mode==='PLAY' && s.group==='OPEN');
  if ('fixed' in s) check(typeof s.fixed==='boolean');
  check(['PLAY','LAB','HYBRID'].includes(s.mode) && ['SOLID','STRIPE','OPEN'].includes(s.group));
  int(s.cap,'fixed' in s ? 1 : 20,100); int(s.explore,0,100); int(s.limit,1,100); int(s.depth,1,5);
  check(typeof s.spin==='boolean');
}
const stages=['WAIT','WAIT_TURN','RACK','SEARCH','SPIN_OPEN','SPIN_VERIFY','AIM','WAIT_AIM','WAIT_ROUTE','TRACK','STOP'];
const routePattern=/^(?:direct|cut|contact|(?:kick\+)?(?:relay\+)?(?:carom|combo)(?:\+bank)?|kick(?:\+bank)?|bank)$/;
function route(name) { return typeof name==='string' && routePattern.test(name); }
// Only the fixed captions emitted by manual assist may appear in screen reports.
const assistLabels=new Set([
  'พร้อมช่วยเล็ง','เลือกลูกบอล','เลือกหลุม','กำลังคำนวณ','กำลังเล็ง','กำลังปรับมุม',
  'เล็งเสร็จแล้ว','อ่านภาพไม่ชัด','ยกเลิกแล้ว','แตะ W เปิดสิทธิ์','ย้าย W และแถบ WP ให้พ้นโต๊ะ',
  'รอไม้แรงพร้อม','แนวทำนายยังไม่ลงหลุม','เปลี่ยนแรงแล้ว • เลือกเป้าใหม่','ไม่พบวิถียิงตรง',
  'ไม่พบวิถีที่ลงหลุมนี้อย่างปลอดภัย','เลือกลูก • หาหลุมให้','กำลังเทียบหลุม','ไม่พบหลุมที่เล็งได้ • เลือกลูกใหม่',
  'รอเทิร์นเรา','รอแถบจัดลูกหรือกรอบเขียวซ้าย','หันไม่ตรง • ลองใหม่','ปรับแนวใหม่',
  'รอขนาดโต๊ะ','รอเห็นตำแหน่งลูก','รอขอบหลุมชัด','รอเห็นลูกครบ','รอเห็นลูกขาว',
  'รอตำแหน่งลูกจากภาพใหม่','รออ่านขอบลูก','รอแถบแรงซ้าย','รอแนวเล็งพร้อม',
  'รออ่านเส้นขาว','รออ่านไม้คิว','รออ่านสปิน','รอภาพโต๊ะใหม่','รอโต๊ะนิ่ง','รอแถบ WP พร้อม',
  'ขยับแนวคิวให้พ้นชิ่ง','รอเกมอยู่ด้านหน้า','คำนวณแนวไม่ได้','ส่งคำสั่งหันไม่ได้','การหันถูกขัดจังหวะ','หมดเวลาช่วยเล็ง',
  'ตรวจตำแหน่งลูกและหลุม','หยุดหัน • ตรวจโต๊ะใหม่','ตรวจเป้าและหลุมใหม่','แนวเล็งเปลี่ยน • เลือกใหม่',
  'หันคิวไม่ได้ • ตรวจพื้นที่โต๊ะ','รอเส้นขาวหลังหันคิว','รอภาพใหม่','ลองหันคิวเพื่ออ่านภาพ'
]);
const assistStates=['IDLE','ACQUIRING','SELECT_BALL','SELECT_POCKET','CALCULATING','AIMING','VERIFYING','READY','FAILED','CANCELLED'];
function assist(a) {
  fields(a,'at_ms assist_state label moves pending solver','control pocket_slot goal_deg power_pct route_kind actual_deg editor short_rail solve_ms solve_phase prepared replans from_state reason frame_gap_ms frame_age_ms turns_completed search_simulations atlas_seed');
  if ('turns_completed' in a) int(a.turns_completed,0,1000);
  if ('search_simulations' in a) int(a.search_simulations,1,10000000);
  if ('atlas_seed' in a) check(a.atlas_seed===true);
  if ('pocket_slot' in a) int(a.pocket_slot,0,5);
  if ('solve_phase' in a) check('solve_ms' in a && ['SEARCH','VERIFY'].includes(a.solve_phase));
  int(a.at_ms,0,Number.MAX_SAFE_INTEGER);
  for (const k of ['solve_ms','frame_gap_ms','frame_age_ms']) if (k in a) int(a[k],0,Number.MAX_SAFE_INTEGER);
  if ('prepared' in a) check(a.prepared===true);
  if ('replans' in a) int(a.replans,1,4);
  if ('from_state' in a) check(['FAILED','CANCELLED'].includes(a.assist_state) && assistStates.includes(a.from_state));
  if ('reason' in a) check(['NO_FRAME','OUT_OF_ORDER','TIME_LIMIT','FRAME_GAP','STALE','UNREADABLE',
    'BALL_COUNT','DISK_FIT','TABLE_FIT','SPIN','POCKET_FIT','REFIT','PREVIEW_MISSED','VERIFY_MISSED','ANGLE_DRIFT',
    'SHAFT_MASK','LOCK_MISSED','KICK_RECHECK','GESTURE_CANCELLED','GESTURE_TIMEOUT','START_REJECTED',
    'CONTINUE_REJECTED','UP_REJECTED','OWNERSHIP_LOST','STOPPED'].includes(a.reason));
  check(assistStates.includes(a.assist_state));
  int(a.moves,0,21);
  check(typeof a.pending==='boolean' && typeof a.solver==='boolean');
  if ('editor' in a) check(typeof a.editor==='boolean');
  if ('short_rail' in a) check(a.short_rail===true && a.editor===true && !('actual_deg' in a));
  if ('control' in a) check(['LEFT_CLOCK','EDITOR'].includes(a.control));
  optional(a,'actual_deg goal_deg',0,360);
  check(('goal_deg' in a)===('power_pct' in a) && ('goal_deg' in a)===('route_kind' in a));
  if ('goal_deg' in a) {
    int(a.power_pct,1,100);
    check(route(a.route_kind));
  }
  check(assistLabels.has(a.label) || ('power_pct' in a &&
    ['กำลังเล็ง','กำลังปรับมุม','เล็งเสร็จแล้ว'].some(s=>a.label===s+' '+a.power_pct+'%')));
}
const visionLabels=new Map(Object.entries({
  OK:'อ่านได้',OVERLAY:'หน้าผลเกม',BLANK:'เฟรมว่าง',SIZE:'ขนาดภาพไม่รองรับ',CLOTH:'แยกสีผ้าไม่ได้',
  BOUNDS:'หาขอบโต๊ะไม่ได้',SHAPE:'ขนาดหรือสัดส่วนโต๊ะไม่ชัด',POCKETS:'ปากหลุมไม่ครบ',
  CLUTTER:'พบวัตถุคล้ายลูกมากเกินไป',NO_BALLS:'ยังหาแนวลูกไม่ได้',IDENTITY:'ระบุลูกได้บางส่วน',
  CUE:'ยังไม่เห็นลูกขาวชัด',COUNT:'จำนวนบนผ้ากับรางยังไม่สอดคล้องกัน',DETECTOR:'ตัวอ่านภาพขัดข้อง'
}));
const powerLabels=['พร้อม','ยกเลิก','รอลูกหยุด','ปล่อยแล้ว','ค้าง','ดึง','รอภาพล่าสุด','แชร์เต็มจอแนวนอน',
  'รอโต๊ะ','รอลูกขาว','วงแดงห้ามแทง • เล็งลูกอื่น','วงเล็งชิดลูกขาว • ปรับแนวไม้','รอแนวเล็ง','เล็งให้นิ่ง',
  'ปล่อยไม้กลับด้านบน','ไม่เห็นแถบแรงซ้าย','แถบแรงซ้าย • อ่านสีข้างไม้ไม่ชัด','รอแถบแรงซ้ายนิ่ง'];
const shotLabels=[...powerLabels,'ส่งคำสั่ง W','ส่งแรงเสร็จ','ส่งแรงไม่สำเร็จ','กำลังตรวจว่าลูกหยุดครบ','รอช็อตนี้จบก่อน',
  'เปิดสิทธิ์ WutFlow • WP ฝึกแรง','ย้าย W และแถบ WP ให้พ้นแถบแรงซ้าย','เปิด 8 Ball Pool เต็มจอแล้วแตะ W อีกครั้ง'];
const stripLabels=new Set(['กำลังรอโต๊ะ','พร้อมช่วยเล็ง','แตะ W เปิดสิทธิ์','รอช็อตหรือการเล็งนี้จบ',...shotLabels.map(s=>s.split(' • ')[0])]);
const trackerLabels=new Set(['รอภาพโต๊ะ','หน้าผลเกม • รอโต๊ะ','กำลังวางลูกขาว • รอให้โต๊ะนิ่ง','กำลังยืนยันโต๊ะ',
  'แถบแรงพร้อม • ตรวจตำแหน่งลูกใหม่','รอแถบแรงซ้าย • ตรวจตำแหน่งใหม่','วงแดงห้ามแทง • เล็งลูกอื่น',
  'กำลังติดตามตำแหน่ง','รอวัดการกระจายหลังเปิดโต๊ะ','ติดตามจากตำแหน่ง','กำลังติดตาม','โต๊ะนิ่ง','กำลังตรวจซ้ำ']);
for (const value of visionLabels.values()) {
  trackerLabels.add(value);
  trackerLabels.add('กำลังติดตาม • '+value);
  trackerLabels.add('หลักฐานไม่พอ • '+value+' • กำลังตรวจเพิ่ม');
}
for (const value of [...trackerLabels]) for (const detail of ['บันทึกคำทายก่อนแทง','รอสอบเทียบ','รอภาพหลุมเพิ่ม','รอแนวเล็งชัด'])
  trackerLabels.add(value+' • '+detail);
for (const count of [0,1,2]) trackerLabels.add(`Lucky Shot • พบลูก ${count}/2 • งดเล็งลงหลุม`);
const resultLabels=new Map(Object.entries({
  NO_STOP:'ยังยืนยันจุดหยุดไม่ได้',NO_FORECAST:'ไม่มีคำทายก่อนแทง',UNSCORED:'หลักฐานจุดหยุดลูกขาวไม่พอ',
  CUE_MISS:'จุดหยุดลูกขาวคลาดเกินหนึ่งลูก',CUE_STOP:'วัดจุดหยุดลูกขาวได้'
}));
function wpEvents(log,shotCount) {
  fields(log,'count omitted entries');
  int(log.count,1,Number.MAX_SAFE_INTEGER);
  int(log.omitted,0,log.count-1);
  let previous=0;
  array(log.entries,log.count-log.omitted).forEach(e=>{
    const {kind,t_ms,...data}=e;
    int(t_ms,previous,Number.MAX_SAFE_INTEGER);
    previous=t_ms;
    const base='kind t_ms label';
    switch (kind) {
      case 'ASSIST':
        check(!('at_ms' in data));
        assist({...data,at_ms:t_ms});
        break;
      case 'VISION':
        fields(e,base+' code');
        check(visionLabels.has(e.code) && visionLabels.get(e.code)===e.label);
        break;
      case 'TRACK':
        fields(e,base);
        check(trackerLabels.has(e.label));
        break;
      case 'RESULT':
        fields(e,base+' code shot_index','cue_error_h');
        check(resultLabels.has(e.code) && resultLabels.get(e.code)===e.label);
        int(e.shot_index,1,shotCount);
        check(('cue_error_h' in e)===['CUE_MISS','CUE_STOP'].includes(e.code));
        if ('cue_error_h' in e) num(e.cue_error_h,0,3);
        break;
      case 'SHOT': case 'POWER':
        fields(e,base+' power_pct');
        int(e.power_pct,1,100);
        check((kind==='SHOT'?shotLabels:powerLabels).includes(e.label));
        break;
      case 'STRIP':
        fields(e,base);
        check(stripLabels.has(e.label) || typeof e.label==='string' && /^เป้า (?:[1-9]\d?|100)%$/.test(e.label));
        break;
      case 'GRID': case 'ROUTE':
        fields(e,base);
        check(['เปิด','ปิด'].includes(e.label));
        break;
      case 'DISPLAY':
        fields(e,base);
        check(['หน้าต่างพร้อม','แสดงวิถีบนจอไม่ได้ • ตรวจขนาดภาพและสิทธิ์หน้าต่างลอย'].includes(e.label));
        break;
      case 'SYSTEM':
        fields(e,base);
        check(['เตรียมวิถีล่วงหน้าไม่สำเร็จ','อ่านหรือบันทึกภาพไม่ได้ • ตรวจพื้นที่ว่างและตัวเข้ารหัส','ทำรายการไม่สำเร็จ • ตรวจพื้นที่ว่างแล้วลองใหม่',
          'รอปิดการบันทึกเดิม','ไม่มีภาพโต๊ะที่อ่านได้ • ย่อแผงเพื่อรับภาพใหม่','หยุดการอัดหรือฟังก์ชันก่อน'].includes(e.label));
        break;
      default: check(false);
    }
  });
}
function stopBasis(s) {
  if (!('stop_basis' in s) || s.stop_basis==='LEFT_CONTROL') return;
  check(['NEXT_AIM','TIMEOUT'].includes(s.stop_basis) &&
    (s.stop_basis==='NEXT_AIM')===('actual_results' in s) && s.failed_cases==='uncertain' &&
    s.usable===false && !s.stroke?.cue_continuous && !s.stroke?.speed && s.potted?.length===0 &&
    !['endpoint_errors','pot_mismatch','physics_examples','grid_result','solo_result','lab'].some(k=>k in s));
  if ('actual_results' in s) observed(s.actual_results);
}
function clock(state,green) {
  check(['LEFT','RIGHT','STILL','UNKNOWN'].includes(state));
  if (state==='LEFT' || state==='STILL') int(green,50,244);
  else check(green===0);
}
function controlLog(log,settings,role) {
  fields(log,'count omitted events','aim');
  if ('aim' in log) check(settings.untimed===true);
  validateAim(log);
  int(log.count,0,Number.MAX_SAFE_INTEGER);
  int(log.omitted,0,log.count);
  check(log.count-log.omitted<=256);
  let previous=0;
  array(log.events,log.count-log.omitted).forEach(e=>{
    const base='t_ms shot kind';
    int(e.t_ms,previous,Number.MAX_SAFE_INTEGER);
    previous=e.t_ms;
    int(e.shot,1,settings.untimed ? Number.MAX_SAFE_INTEGER : settings.limit);
    if (['ROTATE','SPIN','SHOOT','RACK','SETUP'].includes(e.kind)) {
      check(('end_ms' in e)===('delivered' in e));
      if ('delivered' in e) {
        check(typeof e.delivered==='boolean');
        int(e.end_ms,e.t_ms,Number.MAX_SAFE_INTEGER);
      }
    }
    if (e.kind==='SHOOT') {
      fields(e,base+' angle_deg power_pct drag_ms hold_ms','delivered end_ms');
      int(e.power_pct,settings.fixed?settings.cap:1,settings.cap);
      num(e.angle_deg,0,360);
      check([180,300,450,600].includes(e.hold_ms) && e.drag_ms===Math.max(600,e.hold_ms/3*5));
    } else if (e.kind==='SETUP') {
      fields(e,base+' operation','delivered end_ms');
      check(settings.untimed===true && (role==='GRID' ? e.operation==='CUE' :
        role==='TRAIN' && ['CLEAR','ADD','CUE','TARGET'].includes(e.operation)));
    } else if (e.kind==='RACK') {
      fields(e,base,'delivered end_ms');
      check(settings.untimed===true);
    } else if (e.kind==='SPIN') {
      fields(e,base,'selection delivered end_ms');
      check(settings.spin);
      if ('selection' in e) numbers(e.selection,2,-1,1);
    } else if (e.kind==='TURN') {
      fields(e,base+' clock green');
      clock(e.clock,e.green);
    } else if (e.kind==='RECHECK') {
      fields(e,base+' stage reason');
      check(stages.includes(e.stage) && ['CUE','LAYOUT','RINGS','RED','CONTROL','TURN','MOVED','LEFT_CONTROL','PLACEMENT','DRILL_ROUTE','STALE_SOLO'].includes(e.reason));
    } else if (e.kind==='PLAN') {
      const solved='route' in e;
      fields(e,base+' elapsed_ms compute_us steps simulations expedited'+
        (solved?' route goal_deg power_pct spin pots_of_3':''),solved?'pocket':'');
      for (const k of ['elapsed_ms','compute_us','steps','simulations']) int(e[k],0,Number.MAX_SAFE_INTEGER);
      check(typeof e.expedited==='boolean');
      if (solved) {
        check(route(e.route));
        if ('pocket' in e) int(e.pocket,0,5);
        num(e.goal_deg,0,360);
        int(e.power_pct,settings.fixed?settings.cap:1,settings.cap);
        numbers(e.spin,2,-1,1);
        int(e.pots_of_3,0,3);
      }
    } else {
      check(e.kind==='ROTATE');
      fields(e,base+' before_deg goal_deg turn_deg retry memory drag_ms screen from_px to_px',
        'gain delivered end_ms read_ms response_deg learned arc_part pivot_px path_px drag_no accepted_ms sweep_turn_deg sweep_response_deg reset');
      if ('reset' in e) check(role==='AIM'&&e.reset===true&&!e.learned&&!('drag_no' in e));
      if ('arc_part' in e || 'pivot_px' in e) {
        check(settings.untimed===true);
        int(e.arc_part,0,11);
        array(e.pivot_px,2).forEach((x,i)=>num(x,0,e.screen[i]));
      }
      num(e.before_deg,0,360);
      num(e.goal_deg,0,360);
      num(e.turn_deg,-56,56);
      int(e.retry,0,3);
      check(e.turn_deg!==0 && typeof e.memory==='boolean');
      optional(e,'gain',-8,8);
      int(e.drag_ms,90,280);
      array(e.screen,2).forEach(x=>int(x,1,32768));
      check(e.screen[0]>e.screen[1]);
      for (const p of [e.from_px,e.to_px]) array(p,2).forEach((x,i)=>num(x,0,e.screen[i]));
      if ('read_ms' in e || 'response_deg' in e || 'learned' in e) {
        check(e.delivered===true && typeof e.learned==='boolean');
        int(e.read_ms,e.end_ms,Number.MAX_SAFE_INTEGER);
        num(e.response_deg,-180,180);
        if (e.learned) {
          int(e.read_ms-e.end_ms,80,1200);
          const held=e.arc_part>0;
          const turn=held?e.sweep_turn_deg:e.turn_deg;
          const response=held?e.sweep_response_deg:e.response_deg;
          num(Math.abs(turn),4,held?56*(1+e.arc_part):56);
          num(Math.abs(response),.35,held?180:90);
          num(Math.abs(response/turn),.00999,2.00001);
        }
      }
    }
  });
}
function positionalOutcome(p) {
  fields(p,'before_count cue_visible evidence corroborated_count',
         'after_count count_decrease tray_before tray_after group_left_before group_left_after group_right_before group_right_after');
  int(p.before_count,1,16);
  check(typeof p.cue_visible==='boolean');
  if ('after_count' in p) {
    int(p.after_count,0,16);
    check(p.count_decrease===p.before_count-p.after_count);
  } else check(!('count_decrease' in p));
  for (const k of ['tray_before','tray_after']) if (k in p) int(p[k],0,15);
  for (const k of ['group_left_before','group_left_after','group_right_before','group_right_after'])
    if (k in p) int(p[k],0,7);
  if (p.evidence==='TRAY_CORROBORATED') {
    check(p.cue_visible && p.count_decrease>0 && p.corroborated_count===p.count_decrease &&
      p.before_count+p.tray_before===16 && p.after_count+p.tray_after===16);
  } else check(p.corroborated_count===null &&
    p.evidence===(p.count_decrease>0?'COUNT_DECREASE_UNCONFIRMED':'NO_CONFIRMED_POT'));
}
function hypothesis(key) {
  const [kind,...parts]=key.split('-');
  return route(kind) && /^(10|[0-9])-(centre|spin|(?:(?:left|right)(?:draw|follow)?|draw|follow)(?:-deep)?)$/.test(parts.join('-'));
}
function labTrial(t,s) {
  labSettings(s);
  fields(t,'id mode model revision hypothesis exploring target pocket angle_target angle_aligned power_target spin_target predicted_pots evaluation','route finisher');
  check(typeof t.id==='string' && uuid.test(t.id) && t.mode===s.mode && typeof t.model==='string' && version.test(t.model));
  check(typeof t.hypothesis==='string' && hypothesis(t.hypothesis));
  if ('route' in t) check(route(t.route));
  if ('finisher' in t) int(t.finisher,1,15);
  int(t.revision,0,Number.MAX_SAFE_INTEGER);
  check(typeof t.exploring==='boolean');
  int(t.target,1,15); int(t.pocket,0,5); int(t.power_target,s.fixed ? s.cap : 1,s.cap);
  num(t.angle_target,0,360); num(t.angle_aligned,0,360);
  numbers(t.spin_target,2,-1,1);
  array(t.predicted_pots,0,16).forEach(n=>int(n,0,15));
  const e=t.evaluation;
  fields(e,'status ball_errors_h scratch learn','angle_error_deg power_measured power_error_pct spin_error stop_error_h target_potted speed pull');
  check(['OK','VISION','CONTROL','INTERRUPTED','NO_ENDPOINT'].includes(e.status));
  check(e.learn===(e.status==='OK') && typeof e.scratch==='boolean');
  if (e.learn) num(e.stop_error_h,0,3);
  if ('target_potted' in e) check(typeof e.target_potted==='boolean');
  optional(e,'angle_error_deg',0,180); optional(e,'power_measured power_error_pct',0,100);
  optional(e,'spin_error stop_error_h',0,3); optional(e,'speed',0,10); optional(e,'pull',0,1);
  array(e.ball_errors_h,0,16).forEach(pair=>{
    const [id,error]=array(pair,2); int(id,0,15); num(error,0,3);
  });
}
function observed(o) {
  fields(o,'table holes balls confidence','cue_deg aim_deg contact power spin meter pull tray group_left group_right');
  numbers(o.table,4);
  array(o.holes,4,6).forEach(point);
  array(o.balls,0,16).forEach(b=>{
    array(b,5); int(b[0],-1,15); num(b[1]); num(b[2]); num(b[3],.01,.05); num(b[4]);
  });
  num(o.confidence);
  optional(o,'cue_deg aim_deg',0,360);
  optional(o,'power pull',0,1);
  if ('tray' in o) int(o.tray,0,15);
  for (const key of ['group_left','group_right']) if (key in o) int(o[key],0,7);
  if (Object.hasOwn(o,'contact')) point(o.contact);
  if (Object.hasOwn(o,'spin')) numbers(o.spin,2,-1,1);
  if (Object.hasOwn(o,'meter')) numbers(o.meter,4);
}
function positions(a) {
  array(a,1,16).forEach(b=>{
    array(b,4); int(b[0],0,15); num(b[1],-.05,1.05); num(b[2],-.05,1.05); num(b[3],.01,.05);
  });
  check(new Set(a.map(b=>b[0])).size===a.length);
}
function path(a) {
  let t=0;
  array(a,1,10000).forEach(p=>{
    array(p,6); int(p[0],t,60000); t=p[0]; int(p[1],0,15);
    num(p[2],-.05,1.05); num(p[3],-.05,1.05);
    num(p[4],-2500,2500); num(p[5],-2500,2500);
  });
}
function potted(a) { array(a,0,16).forEach(n=>int(n,0,15)); }
function trace(t) {
  fields(t,'path end potted duration_ms stopped events');
  path(t.path); positions(t.end); potted(t.potted);
  int(t.duration_ms,0,16000); check(typeof t.stopped==='boolean');
  array(t.events,0,2048).forEach(e=>{
    numbers(e,10,-10,16000);
    int(e[0],0,t.duration_ms); int(e[1],0,2); int(e[2],0,15); int(e[3],0,[15,3,5][e[1]]);
  });
}
function screenshot(a) {
  array(a,4,50000);
  check(a[0]===324 && a[1]===180 && a.length%2===0);
  let pixels=0;
  for (let i=2;i<a.length;i+=2) {
    int(a[i],1,58320); check(colors.has(a[i+1])); pixels+=a[i];
  }
  check(pixels===58320);
}
function report(r) {
  fields(r,'total usable stage failed recommend_bin',
    'last_failure detection_accuracy angle_deg power rail_deg final comparison');
  for (const k of ['total','usable','failed']) int(r[k],0,2147483647);
  int(r.stage,1,10); int(r.recommend_bin,0,3);
  if (Object.hasOwn(r,'last_failure')) check(typeof r.last_failure==='string' && uuid.test(r.last_failure));
  optional(r,'detection_accuracy',0,1);
  optional(r,'angle_deg power rail_deg final',0,360);
  if (Object.hasOwn(r,'comparison')) {
    const c=r.comparison;
    fields(c,'old new old_error new_error');
    check([c.old,c.new].every(s=>typeof s==='string' && version.test(s)));
    num(c.old_error,0,10); num(c.new_error,0,10);
  }
}
// Frozen outline indices can refer to unlabelled disks. They must never
// be interpreted as training identities or as observed final positions.
function motion(m,frame) {
  fields(m,'paths','target_index contact');
  const size=frame?.balls.length ?? 16;
  if ('target_index' in m) {
    int(m.target_index,0,size-1);
    if(frame) check(frame.balls[m.target_index][0]!==0);
  }
  if ('contact' in m) point(m.contact);
  const seen=new Set();
  array(m.paths,0,size).forEach(row=>{
    array(row,5);
    const [index,from,via,to,pot]=row;
    int(index,0,size-1);check(!seen.has(index));seen.add(index);
    point(from);point(via);point(to);check(typeof pot==='boolean');
    if(frame) check(from[0]===frame.balls[index][1] && from[1]===frame.balls[index][2]);
  });
}
function forecast(f,frame,stationary,uncertain) {
  fields(f,'angle_deg speed samples end potted first_rail'+(stationary?'':' lead_ms'),'drag previous_pocket first_hit motion selected_spin');
  if ('selected_spin' in f) numbers(f.selected_spin,2,-1,1);
  if ('motion' in f) { check(!stationary);motion(f.motion,frame); }
  if ('previous_pocket' in f) {
    check(frame.holes.length===5 && uncertain);
    point(f.previous_pocket);
  }
  int(f.samples,3,2147483647); if (!stationary) int(f.lead_ms,1,350);
  num(f.angle_deg,0,360); num(f.speed,0,10); optional(f,'drag',0,10);
  check(f.angle_deg===(frame.aim_deg ?? frame.cue_deg));
  positions(f.end); potted(f.potted);
  const known=new Set(frame.balls.filter(b=>b[0]>=0 && b[4]>=.74).map(b=>b[0]));
  if ('first_hit' in f) { int(f.first_hit,1,15); check(known.has(f.first_hit)); }
  check(f.end.some(b=>b[0]===0) && f.end.every(b=>known.has(b[0])) && f.potted.every(n=>known.has(n)));
  array(f.first_rail,0,16).forEach(r=>{array(r,2); check(known.has(r[0])); int(r[1],0,3);});
}
// The focus belongs to the same stationary frame. Its target is a
// zero-based outline index, never an inferred number or a global track ID.
function motionScan(v) {
  fields(v,'frames local missing_cue span_ms read_us');
  int(v.frames,2,1000000);
  int(v.local,0,v.frames);
  int(v.missing_cue,0,v.frames);
  int(v.span_ms,1,Number.MAX_SAFE_INTEGER);
  int(v.read_us,0,Number.MAX_SAFE_INTEGER);
}

function focus(f,frame,decision) {
  fields(f,'basis end path','target_index touch');
  check(frame && decision.stable>=2 && !['RETRY','TRACK','CONFIRM','INTERRUPTED'].includes(decision.state));
  check(['PLAN','AIM','CUE'].includes(f.basis) && (f.basis==='PLAN')===('plan' in decision));
  if (f.basis==='PLAN') check(['BALL','CUSHION','POCKET','STOP'].includes(f.end));
  else {
    check(['BALL','LIMIT','UNCERTAIN'].includes(f.end));
    check(f.basis==='AIM' ? 'aim_deg' in frame : !('aim_deg' in frame) && 'cue_deg' in frame);
  }
  const cue=frame.balls.filter(b=>b[0]===0 && b[4]>=.74);
  check(cue.length===1);
  array(f.path,2,f.basis==='PLAN'?9:2).forEach(point);
  check(f.path[0][0]===cue[0][1] && f.path[0][1]===cue[0][2]);
  check(('target_index' in f)===(f.end==='BALL'));
  if (f.end==='BALL') {
    int(f.target_index,0,frame.balls.length-1);
    check(frame.balls[f.target_index][0]!==0 && 'touch' in f);
    if (decision.plan && 'first_hit' in decision.plan)
      check(frame.balls[f.target_index][0]===decision.plan.first_hit);
  }
  check(('touch' in f)===['BALL','CUSHION','POCKET'].includes(f.end));
  if ('touch' in f) point(f.touch);
}

// The gesture is a command. Only a separately observed plateau can
// carry a bar measurement. Neither type can promote a replay to training.
function powerAction(a,shot) {
  fields(a,'id target_pct screen start_px end_px drag_px span_px drag_ms hold_ms frame_ms bucket_ms adjusted aim_deg'+
    (shot?' samples status':''),'expected_ball expected_touch'+
    (shot?' elapsed_ms tip_px measured_pct error_pct touch_error':''));
  check(typeof a.id==='string' && uuid.test(a.id));
  int(a.target_pct,1,100);
  array(a.screen,2).forEach(n=>int(n,1,32768));
  check(a.screen[0]>a.screen[1]);
  for (const p of [a.start_px,a.end_px]) array(p,2).forEach((v,i)=>int(v,1,a.screen[i]-1));
  int(a.drag_px,1,a.screen[1]);
  check(a.start_px[0]===a.end_px[0] && a.end_px[1]-a.start_px[1]===a.drag_px);
  num(a.span_px,1,a.screen[1]);
  int(a.frame_ms,10,200);
  check(a.bucket_ms===[60,100,150,200].find(x=>a.frame_ms<=x));
  check(a.drag_ms===Math.max(600,a.bucket_ms*5) && a.hold_ms===a.bucket_ms*3);
  num(a.aim_deg,0,360);
  check(typeof a.adjusted==='boolean');
  if ('expected_touch' in a) point(a.expected_touch);
  if ('expected_ball' in a) { int(a.expected_ball,1,15); check('expected_touch' in a); }
  if (!shot) return;
  int(a.samples,0,10000);
  check(['MEASURED','CANCELLED','MISSED','INTERRUPTED','UNREADABLE'].includes(a.status));
  if ('elapsed_ms' in a) int(a.elapsed_ms,1,Number.MAX_SAFE_INTEGER);
  optional(a,'tip_px',0,a.screen[1]);
  if ('touch_error' in a) {
    check(shot.failed_cases==='none' && shot.impact && shot.impact.ball===a.expected_ball);
    num(a.touch_error,0,3);
  }
  const measured=a.status==='MEASURED';
  check(measured===('measured_pct' in a) && measured===('error_pct' in a));
  if (measured) {
    check(a.samples>=2 && 'tip_px' in a && 'elapsed_ms' in a && shot.actual_results && shot.stroke);
    num(a.measured_pct,0,100);
    num(a.error_pct,-100,100);
    check(Math.abs(a.measured_pct-a.target_pct-a.error_pct)<.00002);
  }
}

// Real-screen diagnostic predictions are not learning labels.
function rollTrack(r,tracks) {
  int(r.ball, 'track' in r ? -1 : 0, 15);
  if ('track' in r) {
    int(r.track,0,2147483647);
    check(!tracks.has(r.track));
    tracks.add(r.track);
  }
}
function rollPredictions(rows) {
  const tracks=new Set();
  const used=new Set();
  array(rows,1,16).forEach(r=>{
    fields(r,'ball ms from end samples span_ms speed drag distance path rails cushion status','stop_ms actual error tangent rail_tangents rail_profile track');
    rollTrack(r,tracks);
    if(r.ball>=0){check(!used.has(r.ball));used.add(r.ball);}
    int(r.ms,0,60000);point(r.from);point(r.end);int(r.samples,8,112);
    int(r.span_ms,560,1100);num(r.speed,.08,.46);num(r.drag,.01,1);num(r.distance,0,10);num(r.cushion,.25,1);
    optional(r,'tangent',.25,1);
    if ('rail_tangents' in r) numbers(r.rail_tangents,r.rails.length,.25,1);
    if('rail_profile' in r)check(['cue-screen-fit','object-screen-fit','signed-model-estimate','learned-real'].includes(r.rail_profile));
    array(r.path,2,5).forEach(point);array(r.rails,0,3).forEach(e=>int(e,0,3));
    check(r.path.length===r.rails.length+2 && JSON.stringify(r.path[0])===JSON.stringify(r.from) &&
          JSON.stringify(r.path.at(-1))===JSON.stringify(r.end));
    check(['PENDING','GAP','CONTACT_OR_POCKET','UNCONFIRMED','MEASURED'].includes(r.status));
    for(const key of ['stop_ms','actual','error'])check((key in r)===(r.status==='MEASURED'));
    if(r.status==='MEASURED'){int(r.stop_ms,r.ms+1,60000);point(r.actual);num(r.error,0,3);}
  });
}
function physicsExamples(o) {
  const has='physics_examples' in o;
  check(('physics_session' in o)===has && ('physics_expert_outputs' in o)===has);
  if(!has)return;
  check(typeof o.physics_session==='string' && uuid.test(o.physics_session));
  int(o.physics_expert_outputs,0,6);
  array(o.physics_examples,1,192).forEach(e=>{
    fields(e,'kind ball speed incidence measured');
    check(['DRAG','NORMAL','TANGENT'].includes(e.kind));
    int(e.ball,0,15);num(e.speed,.03,1.5);num(e.incidence);
    check(o.roll_predictions?.some(r=>r.ball===e.ball && r.status==='MEASURED'));
    num(e.measured,e.kind==='DRAG'?.025:.25,e.kind==='DRAG'?.25:1);
  });
}
function survey(s,resolution) {
  fields(s,'schema source resolution cloth_px pockets_uv diamonds columns_uv rows_uv measured_count complete rail_counts supported_grid');
  check(s.schema===1 && s.source==='real_screen' && s.supported_grid===true);
  array(s.resolution,2).forEach((n,i)=>check(n===resolution[i]));
  array(s.cloth_px,4).forEach((n,i)=>int(n,0,resolution[i%2]));
  const [l,t,r,b]=s.cloth_px;
  check(r>l && b>t);
  array(s.pockets_uv,6).forEach(point);
  const counts=[0,0,0,0], found=new Set();
  int(s.measured_count,8,18);
  array(s.diamonds,s.measured_count).forEach(d=>{
    fields(d,'rail step pixel uv');
    int(d.rail,0,3);
    int(d.step,1,d.rail<2?7:3);
    check(d.step!==4 && !found.has(8*d.rail+d.step));
    found.add(8*d.rail+d.step);
    counts[d.rail]++;
    array(d.pixel,2).forEach((n,i)=>num(n,0,resolution[i]));
    point(d.uv);
    check(Math.abs((d.pixel[0]-l)/(r-l)-d.uv[0])<.0001 && Math.abs((d.pixel[1]-t)/(b-t)-d.uv[1])<.0001);
  });
  array(s.rail_counts,4).forEach((n,i)=>check(n===counts[i]));
  check(s.complete===(found.size===18));
  for(const [axis,n] of [[s.columns_uv,8],[s.rows_uv,4]]) {
    array(axis,n+1).forEach((v,i)=>num(v,i/n-.035,i/n+.035));
    check(axis[0]===0 && axis[n]===1);
  }
}
function record(o) {
  const base='id time_ms source app_version model_versions resolution observations trajectories failed_cases usable';
  if (o.source==='screen') {
    fields(o,'id time_ms source app_version model_versions resolution frames encode_ms failed_cases usable',
           'diagnostics session_id part session_ms first_frame decisions focus_review frame_indices captured_frames sample_stride frame_issues unreadable_frames shot_records shot_count omitted_shot_details focus_reviews review_count report_sampling capture_settings video_clock lab_stop lab_control training aim_drill recording_end_reason wp_events');
    if ('wp_events' in o) {
      check(o.video_clock==='surface_elapsed' && o.capture_settings?.recording_privacy==='WP_TABLE_ONLY_HUD_MASK_V1' &&
        !o.capture_settings.lab && !o.capture_settings.aim_lesson && !o.capture_settings.board_survey_enabled && !o.training);
      wpEvents(o.wp_events,o.shot_count);
    }
    if('recording_end_reason' in o) check(typeof o.recording_end_reason==='string' && /^(?:[A-Z_]{1,48}|[ก-๛][ก-๛0-9 A-Za-z.()%•…/–+×<>°\-]{0,160})$/u.test(o.recording_end_reason));
    check(o.usable===false && o.failed_cases==='uncertain');
    int(o.encode_ms,0,Number.MAX_SAFE_INTEGER);
    let t=-1;
    check(Array.isArray(o.frames) && (o.frames.length>0 || o.video_clock==='surface_elapsed'));
    if('video_clock' in o)check(o.video_clock==='surface_elapsed');
    if ('training' in o || o.capture_settings?.learning_role==='TRAIN') {
      const t=validateTraining(o);
      check(createHash('sha256').update(t.checkpoint).digest('hex')===t.checkpoint_sha256);
    }
    if ('aim_drill' in o || o.capture_settings?.aim_lesson) {
      check('frame_indices' in o);
      validateAimDrill(o);
      controlLog(o.lab_control,{untimed:true},'AIM');
    } else if ('lab_control' in o) {
      check(o.video_clock==='surface_elapsed' && o.capture_settings?.lab && 'frame_indices' in o);
      const settings=o.capture_settings;
      const lab=settings.locked_pct===undefined?settings.lab:{...settings.lab,cap:settings.locked_pct};
      controlLog(o.lab_control,lab,settings.grid_lab?'GRID':settings.learning_role);
      if (settings.manual_solo) check(o.lab_control.events.every(e=>e.kind==='SHOOT'||e.kind==='RECHECK'));
    }
    if ('lab_stop' in o) {
      check(o.video_clock==='surface_elapsed' && o.capture_settings?.lab && 'frame_indices' in o);
      check(['ENDED','USER','CONTROL','VISION','MOVED','AIM','NO_RESPONSE','TIMEOUT','CHECK','LIMIT'].includes(o.lab_stop));
    }
    if ('diagnostics' in o || 'part' in o || 'session_id' in o) {
      check(typeof o.session_id==='string' && uuid.test(o.session_id));
      int(o.part,0,2147483647);
      const issues=new Set(['OK','OVERLAY','BLANK','SIZE','CLOTH','BOUNDS','SHAPE','POCKETS','CLUTTER',
                            'NO_BALLS','IDENTITY','CUE','COUNT','DETECTOR']);
      array(o.diagnostics,o.frames.length).forEach((row,i)=>{
        const [reason,mask,candidates,box]=array(row,4);
        check(issues.has(reason));
        if (o.frames[i][1]===null) check(reason!=='OK');
        int(mask,0,63);
        int(candidates,0,4096*4096);
        if (box!==null) array(box,4).forEach((v,j)=>int(v,0,o.resolution[j%2]));
      });
    }
    if ('decisions' in o || 'session_ms' in o || 'first_frame' in o || 'focus_review' in o) {
      check('diagnostics' in o);
      int(o.session_ms,0,Number.MAX_SAFE_INTEGER);
      int(o.first_frame,0,Number.MAX_SAFE_INTEGER);
      if (o.part===0) check(o.session_ms===0 && o.first_frame===0);
      if ('focus_review' in o) {
        const r=o.focus_review;
        fields(r,'frame kind','point');
        check(o.part>0);
        int(r.frame,0,o.first_frame-1);
        check(['MATCH','CUE','TARGET','POINT'].includes(r.kind));
        check(('point' in r)===(r.kind!=='MATCH'));
        if ('point' in r) numbers(r.point,2);
      }
      const states=new Set(['RETRY','END','INTERRUPTED','TRACK','CONFIRM','FORECAST',
                            'WAIT_PULL','CALIBRATE','CHECK_POCKETS','CHECK_AIM']);
      array(o.decisions,o.frames.length).forEach((d,i)=>{
        if (d===null) return;
        fields(d,'state scan_us stable tracks','shot_id plan focus power_action roll_paths preview lab_stage lab_goal_deg lab_turn_deg lab_turns lab_retries lab_bank lab_route lab_kick_rail lab_target_basis lab_wait lab_spin_basis lab_spin_selected lab_clock lab_green assist turn_signal practice_control left_rest survey lab_cue fine_grid_enabled');
        if ('fine_grid_enabled' in d) check(typeof d.fine_grid_enabled==='boolean' &&
          (!d.fine_grid_enabled || !o.capture_settings?.lab && !o.capture_settings?.board_survey_enabled && !o.capture_settings?.aim_lesson));
        if ('lab_cue' in d) check(['PLACING','AIM_ONLY'].includes(d.lab_cue));
        if ('survey' in d) {
          const s=d.survey;
          fields(s,'diamonds cue_cell verified all_diamonds_visible covered_cells');
          check(o.capture_settings.board_survey_enabled && typeof s.verified==='boolean');
          int(s.diamonds,0,18);
          check(s.all_diamonds_visible===(s.diamonds===18));
          check(s.cue_cell===null || /^[A-H][1-4]$/.test(s.cue_cell));
          int(s.covered_cells,0,32);
        }
        if ('assist' in d || 'turn_signal' in d || 'practice_control' in d || 'left_rest' in d) {
          check(['LEFT','RIGHT','STILL','UNKNOWN'].includes(d.turn_signal));
          check(typeof d.practice_control==='boolean' && typeof d.left_rest==='boolean');
          if ('assist' in d) assist(d.assist);
        }
        if (Object.keys(d).some(k=>k.startsWith('lab_'))) check(o.capture_settings?.lab && stages.includes(d.lab_stage));
        if (d.lab_stage==='RACK') check(o.capture_settings.lab.untimed===true);
        if ('lab_clock' in d || 'lab_green' in d) clock(d.lab_clock,d.lab_green);
        if ('lab_target_basis' in d) check(['WHITE_RIM','PRIOR_WHITE_RIM'].includes(d.lab_target_basis));
        if ('lab_wait' in d) check(d.lab_wait===({WAIT:'CUE_REACQUIRE',WAIT_AIM:'AIM_RESPONSE',WAIT_ROUTE:'NO_SAFE_ROUTE'})[d.lab_stage]);
        if ('lab_spin_basis' in d) check(d.lab_spin_basis==='DEFAULT_CENTER');
        if ('lab_spin_selected' in d) numbers(d.lab_spin_selected,2,-1,1);
        if ('lab_retries' in d) { check(d.lab_stage==='AIM'); int(d.lab_retries,0,4); }
        if ('lab_bank' in d) check(d.lab_stage==='AIM' && typeof d.lab_bank==='boolean');
        if ('lab_route' in d) check(d.lab_stage==='AIM' && route(d.lab_route));
        if ('lab_kick_rail' in d) { check(d.lab_stage==='AIM'); int(d.lab_kick_rail,0,3); }
        if ('lab_goal_deg' in d || 'lab_turn_deg' in d || 'lab_turns' in d) {
          check(d.lab_stage==='AIM');
          int(d.lab_turns,0,28);
          optional(d,'lab_goal_deg',0,360);
          optional(d,'lab_turn_deg',-56,56);
          if ('lab_turn_deg' in d) check(d.lab_turns>0 && d.lab_turn_deg!==0);
        }
        if ('power_action' in d) powerAction(d.power_action,null);
        if ('roll_paths' in d) {
          check(d.state==='TRACK');
          const tracks=new Set();
          array(d.roll_paths,1,16).forEach(r=>{
            fields(r,'ball path','track');rollTrack(r,tracks);
            if ('track' in r) check(d.tracks.includes(r.track));
            array(r.path,2,5).forEach(point);
          });
        }
        check(states.has(d.state));
        int(d.scan_us,0,Number.MAX_SAFE_INTEGER);
        int(d.stable,0,2147483647);
        const frame=o.frames[i][1];
        array(d.tracks,frame?.balls.length ?? 0).forEach(key=>int(key,0,2147483647));
        check(new Set(d.tracks).size===d.tracks.length);
        if ('shot_id' in d) check(typeof d.shot_id==='string' && uuid.test(d.shot_id));
        check(('plan' in d)===(d.state==='FORECAST'));
        if ('plan' in d) {
          check(d.stable>=2 && frame?.pull>=.035 && !('shot_id' in d));
          forecast(d.plan,frame,true,true);
        }
        if ('preview' in d) {
          check(frame && !['TRACK','RETRY','INTERRUPTED','END'].includes(d.state));
          const p=d.preview;
          fields(p,'target_pct history contact_only paths','target_index');
          int(p.target_pct,1,100);
          check(typeof p.history==='boolean' && typeof p.contact_only==='boolean');
          const cue=frame.balls.findIndex(b=>b[0]===0);
          check(cue>=0 && ('cue_deg' in frame || 'aim_deg' in frame));
          if ('target_index' in p) {
            int(p.target_index,0,frame.balls.length-1);
            check(p.target_index!==cue);
          }
          const indices=new Set();
          array(p.paths,1,frame.balls.length).forEach(line=>{
            const [index,end,pot]=array(line,3);
            int(index,0,frame.balls.length-1);
            check(!indices.has(index) && typeof pot==='boolean');
            if (p.contact_only) check(index===cue && !pot && 'target_index' in p);
            indices.add(index);
            point(end);
          });
          check(indices.has(cue));
        }
        if ('focus' in d) focus(d.focus,frame,d);
      });
    }
    if ('frame_indices' in o) {
      check(o.part===0 && o.first_frame===0);
      int(o.captured_frames,o.frames.length,Number.MAX_SAFE_INTEGER);
      int(o.sample_stride,1,Number.MAX_SAFE_INTEGER);
      let previous=-1;
      array(o.frame_indices,o.frames.length).forEach(n=>{int(n,previous+1,o.captured_frames-1);previous=n;});
      check(o.captured_frames===0 ? previous===-1 : o.frame_indices[0]===0 && previous===o.captured_frames-1);
      check(Object.values(o.frame_issues).every(n=>Number.isSafeInteger(n)&&n>=0));
      check(Object.values(o.frame_issues).reduce((a,b)=>a+b,0)===o.captured_frames);
      int(o.unreadable_frames,0,o.captured_frames);
      int(o.shot_count,0,Number.MAX_SAFE_INTEGER);
      int(o.omitted_shot_details,0,o.shot_count);
      array(o.shot_records,o.shot_count-o.omitted_shot_details).forEach(shot=>{
        fields(shot,'t_ms id','lab lab_recovery solo_result stop_basis positional_outcome cue_route potted time_ms failed_cases usable stroke power_action impact observed_contacts forecast actual_results roll_predictions physics_session physics_examples physics_expert_outputs survey_start_cell grid_result grid_path motion_scan');
        if ('motion_scan' in shot) motionScan(shot.motion_scan);
        if ('grid_path' in shot) {
          check('grid_result' in shot);
          let last=-1;
          array(shot.grid_path,5,13).forEach(p=>{
            const [ms,x,y,u,v,e]=array(p,6);
            int(ms,last+1,30000); if(last<0)check(ms===0); last=ms;
            num(x,0,2); num(y); num(u,-.12,2.12); num(v,-.12,1.12); num(e,0,3);
            check(Math.abs(Math.hypot(x-u,y-v)-e)<.0001);
          });
        }
        if ('grid_result' in shot) {
          const g=shot.grid_result;
          fields(g,'revision validation origin target angle power before after');
          check(o.capture_settings.grid_lab===true && shot.stop_basis==='LEFT_CONTROL' &&
            shot.failed_cases==='none' && typeof g.validation==='boolean' && shot.stroke?.cue_continuous===true);
          int(g.revision,0,Number.MAX_SAFE_INTEGER);
          numbers(g.origin,2); numbers(g.target,2);
          num(g.angle,0,360); num(g.power,10,100);
          if (shot.power_action) check(shot.power_action.status==='MEASURED' &&
            Math.abs(shot.power_action.measured_pct-g.power)<.001 && shot.power_action.aim_deg===g.angle);
          for (const a of [g.before,g.after]) {
            fields(a,'mae_h stop_h bank_deg post_bank_h extra_banks miss');
            num(a.mae_h,0,3); if (a.miss) check(a.stop_h===null); else num(a.stop_h,0,3);
            array(a.bank_deg,0,200).forEach(v=>{if(v!==null)num(v,0,180);});
            array(a.post_bank_h,a.bank_deg.length).forEach(v=>{if(v!==null)num(v,0,3);});
            int(a.extra_banks,0,200); check(typeof a.miss==='boolean');
          }
        }
        if ('survey_start_cell' in shot) check(o.capture_settings.board_survey_enabled && /^[A-H][1-4]$/.test(shot.survey_start_cell));
        stopBasis(shot);
        if ('solo_result' in shot) {
          const r=shot.solo_result;
          fields(r,'basis reason partition target_pct cue_stop generation','measured_pct error_h');
          check(o.training && o.capture_settings?.training_drill==='SOLO' &&
            ['FIT','SHADOW','PAIR'].includes(r.partition) && ['STOP','PATH','SKIP'].includes(r.basis));
          check(['OK','CONTROL','NO_MOTION','NO_STOP','GAP','SPIN','ANGLE','SOLO_POWER','SOLO_ANGLE',
                 'SOLO_TABLE','DUPLICATE','NO_EVENT'].includes(r.reason));
          int(r.target_pct,10,o.capture_settings.lab.cap);
          point(r.cue_stop);
          int(r.generation,0,o.training.generation);
          optional(r,'measured_pct',0,100);
          optional(r,'error_h',0,3);
          check((r.reason==='OK')===(r.basis!=='SKIP'));
          if (r.basis!=='SKIP') {
            num(r.measured_pct,10,o.capture_settings.lab.cap);
            check(Math.abs(r.target_pct-r.measured_pct)<=2.5);
            num(r.error_h,0,3);
          }
          if (r.basis==='STOP') check(r.partition==='FIT' && shot.stop_basis==='LEFT_CONTROL');
        }
        if ('positional_outcome' in shot) positionalOutcome(shot.positional_outcome);
        if ('cue_route' in shot) {
          fields(shot.cue_route,'class error_h');
          check(typeof shot.cue_route.class==='string' && hypothesis(shot.cue_route.class));
          num(shot.cue_route.error_h,0,3);
        }
        if ('lab' in shot) labTrial(shot.lab,o.capture_settings?.lab);
        if ('lab_recovery' in shot) {
          const result=shot.lab_recovery;
          fields(result,'reason continue learn');
          check(o.capture_settings?.lab && o.video_clock==='surface_elapsed' &&
            typeof result.continue==='boolean' && result.learn===false);
          check(['NO_SHOT_EVIDENCE','POWER','CUE_REACQUIRE','UNCERTAIN','FRESH_TABLE',
                 'FOUL_OR_TURN','CONTROL','VISION','NO_ENDPOINT','INTERRUPTED'].includes(result.reason));
          if (result.reason==='NO_SHOT_EVIDENCE') check(!result.continue);
        }
        if ('potted' in shot) array(shot.potted,0,16).forEach(n=>int(n,0,15));
        int(shot.t_ms,0,o.frames.at(-1)?.[0]??0);
        check(typeof shot.id==='string' && uuid.test(shot.id));
        if (shot.forecast && 'motion' in shot.forecast) motion(shot.forecast.motion);
        if('roll_predictions' in shot)rollPredictions(shot.roll_predictions);
        physicsExamples(shot);
      });
      int(o.review_count,0,Number.MAX_SAFE_INTEGER);
      check(Array.isArray(o.focus_reviews)&&o.focus_reviews.length<=o.review_count);
      for(const r of o.focus_reviews) {
        fields(r,'frame kind','point');
        int(r.frame,0,o.captured_frames-1);
        check(['MATCH','CUE','TARGET','POINT'].includes(r.kind));
        check(('point' in r)===(r.kind!=='MATCH'));
        if('point' in r) numbers(r.point,2);
      }
      check(typeof o.report_sampling==='string');
      check(o.capture_settings && typeof o.capture_settings==='object' && Object.keys(o.capture_settings).every(k=>['target_pct','live_route','fine_grid_enabled','lab','learning_role','aim_lesson','training_drill','practice_winner','locked_pct','manual_solo','recording_privacy','board_survey_enabled','board_survey','grid_lab'].includes(k)));
      const s=o.capture_settings;
      if ('fine_grid_enabled' in s) check(typeof s.fine_grid_enabled==='boolean' &&
        (!s.fine_grid_enabled || !s.lab && !s.board_survey_enabled && !s.aim_lesson));
      if ('board_survey_enabled' in s) check(typeof s.board_survey_enabled==='boolean');
      if ('grid_lab' in s) check(s.grid_lab===true && s.board_survey_enabled && !s.learning_role &&
        s.lab?.untimed===true && !s.lab.fixed && !s.lab.spin && s.lab.cap===100);
      if ('board_survey' in s) { check(s.board_survey_enabled); survey(s.board_survey,o.resolution); }
      if ('recording_privacy' in s) check(s.recording_privacy==='WP_TABLE_ONLY_HUD_MASK_V1');
      if ('locked_pct' in s) {
        check(o.training && s.learning_role==='TRAIN' && s.lab?.fixed===true && s.target_pct===s.locked_pct);
        int(s.locked_pct,10,s.lab.cap);
        check(o.training.examples.every(x=>x.target_pct===s.locked_pct));
        check(o.shot_records.every(x=>!x.solo_result || x.solo_result.target_pct===s.locked_pct));
      }
      if ('manual_solo' in s) check(s.manual_solo===true && s.training_drill==='SOLO' && 'locked_pct' in s);
      if ('practice_winner' in o.capture_settings) {
        const {practice_winner:w,learning_role,lab}=o.capture_settings;
        validatePracticeVersion(w);
        check(!learning_role && lab?.untimed===true && uuid.test(w.id) && w.parent && w.parent!==w.id && w.tune &&
          w.model.version===o.model_versions.version &&
          w.model.coefficients.every((x,i)=>x===o.model_versions.coefficients[i]));
      }
      if ('training_drill' in o.capture_settings) check(o.training && o.capture_settings.learning_role==='TRAIN');
      if ('learning_role' in o.capture_settings) check(o.capture_settings.lab?.untimed===true&&
        ['TRAIN','VALIDATION','TEST'].includes(o.capture_settings.learning_role));
      if ('lab' in o.capture_settings) labSettings(o.capture_settings.lab);
      optional(o.capture_settings,'target_pct',1,100);
      if('live_route' in o.capture_settings)check(typeof o.capture_settings.live_route==='boolean');
    }
    for (const frame of o.frames) {
      const [ms,d]=array(frame,2);
      int(ms,t+1,Number.MAX_SAFE_INTEGER);
      if (t<0) check(ms===0);
      t=ms;
      if (d!==null) observed(d);
    }
  } else if (o.source==='observation') {
    fields(o,base+' potted','actual_results stroke forecast endpoint_errors pot_mismatch observed_contacts power_action impact roll_predictions physics_session physics_examples physics_expert_outputs stop_basis motion_scan');
    if ('motion_scan' in o) motionScan(o.motion_scan);
    stopBasis(o);
    if ('power_action' in o) powerAction(o.power_action,o);
    if ('roll_predictions' in o) rollPredictions(o.roll_predictions);
    physicsExamples(o);
    if ('impact' in o) {
      const h=o.impact;
      fields(h,'ms ball point','post_ms post_speed');
      int(h.ms,0,60000); int(h.ball,1,15); point(h.point);
      check(o.observed_contacts?.some(e=>e[0]===h.ms && e[1]===0 && e[2]===0 && e[3]===h.ball));
      check(('post_ms' in h)===('post_speed' in h));
      if ('post_ms' in h) {
        const [a,b]=array(h.post_ms,2);
        int(a,h.ms+1,h.ms+200); int(b,a+1,a+200);
        num(h.post_speed,0,10);
        check([a,b].every(ms=>o.trajectories.some(p=>p[0]===ms && p[1]===h.ball)));
      }
    }
    if (Object.hasOwn(o,'stroke')) {
      const s=o.stroke;
      fields(s,'pull samples','speed travel cue_continuous drag');
      num(s.pull); int(s.samples,0,10000);
      check(s.pull===o.observations.pull);
      if ('cue_continuous' in s) check(s.cue_continuous===true);
      if ('travel' in s || 'speed' in s) check(s.cue_continuous===true && s.samples>=3);
      if ('drag' in s) check('speed' in s);
      optional(s,'speed drag',0,10);
      optional(s,'travel',0,1000);
    }
    if ('forecast' in o) {
      check('stroke' in o && o.stroke.pull>=.035);
      const f=o.forecast;
      forecast(f,o.observations,false,o.failed_cases==='uncertain');
    }
    if ('endpoint_errors' in o || 'pot_mismatch' in o) {
      check('forecast' in o && 'actual_results' in o && o.failed_cases==='none');
      potted(o.pot_mismatch);
      array(o.endpoint_errors,0,16).forEach(r=>{array(r,2); int(r[0],0,15); num(r[1],0,3);});
    }
    check(o.usable===false);
    observed(o.observations);
    if (Object.hasOwn(o,'actual_results')) observed(o.actual_results);
    path(o.trajectories); potted(o.potted);
    if ('observed_contacts' in o) {
      const seen=new Set(o.trajectories.map(([ms,id])=>ms*16+id));
      let last=0;
      array(o.observed_contacts,1,64).forEach(e=>{
        const [ms,kind,id,other]=array(e,4);
        int(ms,last,60000); last=ms;
        int(kind,0,1); int(id,0,15); int(other,0,kind===0?15:3);
        check(seen.has(ms*16+id) && (kind!==0 || (other!==id && seen.has(ms*16+other))));
      });
    }
  } else {
    check(o.source==='simulator');
    fields(o,base+' stage bin table holes hits expected screenshots errors passed','training_reports review_of');
    if (Object.hasOwn(o,'review_of')) {
      check(o.stage===10);
      const [stage,bin,seed]=array(o.review_of,3);
      int(stage,2,9); int(bin,0,3); check(bin===o.bin); int(seed,0,2147483647);
    }
    int(o.stage,1,10); int(o.bin,0,3);
    numbers(o.table,4); array(o.holes,6).forEach(point);
    int(o.expected,1,16); int(o.hits,0,o.expected);
    if (o.observations!==null) observed(o.observations);
    check(typeof o.passed==='boolean' && typeof o.usable==='boolean');
    array(o.trajectories,1,2).forEach(s=>{
      fields(s,'start shot predictions actual_results');
      positions(s.start); numbers(s.shot,4,-360,360); num(s.shot[1]);
      num(Math.hypot(s.shot[2],s.shot[3]),0,1.0001);
      trace(s.predictions); trace(s.actual_results);
    });
    array(o.screenshots,2*o.trajectories.length).forEach(screenshot);
    fields(o.errors,'final speed distance impacts pockets','angle_deg power rail_deg');
    Object.values(o.errors).forEach(n=>num(n,0,4096));
    if (Object.hasOwn(o,'training_reports')) report(o.training_reports);
  }
  check(['none','lesson','uncertain','events'].includes(o.failed_cases));
  check(typeof o.id==='string' && uuid.test(o.id));
  int(o.time_ms,1,9999999999999);
  array(o.resolution,2).forEach(n=>int(n,1,4096));
  const m=o.model_versions;
  fields(m,'game_id schema version coefficients');
  check(m.game_id==='pool' && m.schema===1 && [m.version,o.app_version].every(s=>typeof s==='string' && version.test(s)));
  numbers(m.coefficients,5,0,3);
}
export function validatePool(raw) {
  check(raw.length>0 && raw.length<=1_400_000);
  const text=new TextDecoder('utf-8',{fatal:true}).decode(raw);
  const batch=JSON.parse(text);
  fields(batch,'game_id schema confirmed records');
  check(batch.schema===1 && batch.confirmed===true && batch.game_id==='pool');
  array(batch.records,1,12).forEach(record);
  check(new Set(batch.records.map(r=>r.id)).size===batch.records.length);
  return text;
}
