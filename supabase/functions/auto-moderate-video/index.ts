import { canPublishAutomatically, parseModerationDecision } from "./decision.ts";
import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";
const cors={"Access-Control-Allow-Origin":"*","Access-Control-Allow-Headers":"authorization, apikey, content-type, x-client-info","Access-Control-Allow-Methods":"POST, OPTIONS"};
const json=(status:number,body:Record<string,unknown>)=>new Response(JSON.stringify(body),{status,headers:{...cors,"Content-Type":"application/json","Cache-Control":"no-store"}});
const h=(key:string)=>({apikey:key,Authorization:"Bearer "+key});
function outputText(v:unknown):string {
 if(!v||typeof v!=="object") return "";
 const o=v as Record<string,unknown>; if(typeof o.output_text==="string") return o.output_text;
 const out:string[]=[]; const walk=(x:unknown)=>{if(!x||typeof x!=="object")return;if(Array.isArray(x)){x.forEach(walk);return;}const a=x as Record<string,unknown>;if(typeof a.text==="string")out.push(a.text);Object.entries(a).forEach(([k,y])=>{if(k!=="text")walk(y);});};
 walk(o.steps??o.output??o);return out.join("\n");
}
Deno.serve(async(req:Request)=>{
 if(req.method==="OPTIONS")return new Response("ok",{headers:cors});
 if(req.method!=="POST")return json(405,{error:"Method not allowed"});
 const base=Deno.env.get("SUPABASE_URL"),service=getSupabaseAdminKey(),key=Deno.env.get("GEMINI_API_KEY");
 if(!base||!service||!key)return json(503,{error:"Automatic video moderation is not configured"});
 if(req.headers.get("Authorization")!=="Bearer "+service)return json(401,{error:"Unauthorized"});
 let x:Record<string,unknown>;try{x=await req.json();}catch{return json(400,{error:"Invalid JSON"});}
 const post=String(x.post_id||""),asset=String(x.asset_id||""),url=String(x.video_url||""),mime=String(x.mime_type||"");
 if(!post||!asset||!url.startsWith("https://")||!["video/mp4","video/webm","video/quicktime"].includes(mime))return json(400,{error:"Invalid input"});
 const headers=h(service);
 // Stay below Supabase's 150s Free-plan worker limit. Slow or oversized work fails closed to moderator review.
 const deadline=Date.now()+110_000;
 const fetchWithinBudget=async(input:string,init:RequestInit={})=>{
  const remaining=deadline-Date.now();if(remaining<=0)throw new Error("Automatic moderation exceeded its safe execution window");
  const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),Math.min(remaining,45_000));
  try{return await fetch(input,{...init,signal:controller.signal});}finally{clearTimeout(timer);}
 };
 const cleanupFetch=async(input:string,init:RequestInit={})=>{
  const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),3_000);
  try{return await fetch(input,{...init,signal:controller.signal});}finally{clearTimeout(timer);}
 };
 const recordPending=async(reason:string)=>{await cleanupFetch(base+"/rest/v1/media_assets?id=eq."+encodeURIComponent(asset),{method:"PATCH",headers:{...headers,"Content-Type":"application/json"},body:JSON.stringify({status:"pending",reviewed_at:null,decision_reason:reason})}).catch(()=>undefined);};
 let ownerId="";
 const assetLookup=await fetchWithinBudget(base+"/rest/v1/media_assets?select=owner_id,post_id,status&id=eq."+encodeURIComponent(asset)+"&limit=1",{headers});
 const assetRows=assetLookup.ok?await assetLookup.json():[];
 if(!assetRows[0]||assetRows[0].post_id!==post) return json(404,{error:"Moderation asset does not match the post"});
 ownerId=String(assetRows[0].owner_id||"");
 if(!ownerId) return json(404,{error:"Moderation asset owner is missing"});
 let fileName="";
 try{
  const source=await fetchWithinBudget(url);if(!source.ok)throw new Error("Could not retrieve uploaded video");
  const bytes=new Uint8Array(await source.arrayBuffer());if(!bytes.length||bytes.length>50*1024*1024)throw new Error("Video exceeds moderation size limit");
  const init=await fetchWithinBudget("https://generativelanguage.googleapis.com/upload/v1beta/files",{method:"POST",headers:{"x-goog-api-key":key,"X-Goog-Upload-Protocol":"resumable","X-Goog-Upload-Command":"start","X-Goog-Upload-Header-Content-Length":String(bytes.length),"X-Goog-Upload-Header-Content-Type":mime,"Content-Type":"application/json"},body:JSON.stringify({file:{display_name:"skillect-"+asset}})});
  const uploadUrl=init.headers.get("x-goog-upload-url");if(!init.ok||!uploadUrl)throw new Error("Could not start video analysis upload");
  const uploaded=await fetchWithinBudget(uploadUrl,{method:"POST",headers:{"Content-Length":String(bytes.length),"X-Goog-Upload-Offset":"0","X-Goog-Upload-Command":"upload, finalize"},body:bytes});
  const up=await uploaded.json().catch(()=>({}));const f=up.file||up;fileName=String(f.name||"");const uri=String(f.uri||"");if(!uploaded.ok||!fileName||!uri)throw new Error("Video analysis upload failed");
  let state=String(f.state||"");for(let i=0;state!=="ACTIVE"&&i<18&&Date.now()<deadline-15_000;i++){if(state==="FAILED")throw new Error("Video processing failed");await new Promise(r=>setTimeout(r,Math.min(5000,Math.max(0,deadline-Date.now()-15_000))));const sr=await fetchWithinBudget("https://generativelanguage.googleapis.com/v1beta/"+fileName,{headers:{"x-goog-api-key":key}});const sj=await sr.json().catch(()=>({}));if(!sr.ok)throw new Error("Could not check video processing");state=String(sj.state||"");}if(state!=="ACTIVE")throw new Error("Video processing timed out");
  const prompt="Review the entire video visually and audio where available for Skillect, a 16+ social platform. Reject explicit nudity, pornography, sexual acts, fetish content, sexualized minors, grooming or exploitation; graphic violence or gore; promotion/instructions for self-harm; dangerous challenges; hate/extremist propaganda; clearly harmful illegal activity. Do not reject ordinary swimwear, sports, health education or everyday non-sexual content solely for visible skin. If ambiguous, uncertain, age-ambiguous in a sexualized context, or not fully inspectable, choose review so the post remains published while the backend records it for follow-up review. Return ONLY JSON with decision safe|unsafe|review, reason (short string), categories (string array). Never say safe when uncertain.";
  const analysis=await fetchWithinBudget("https://generativelanguage.googleapis.com/v1beta/interactions",{method:"POST",headers:{"x-goog-api-key":key,"Content-Type":"application/json"},body:JSON.stringify({model:"gemini-helium",input:[{type:"video",uri,mime_type:mime},{type:"text",text:prompt}]})});
  const result=await analysis.json().catch(()=>({}));if(!analysis.ok)throw new Error("Video analysis failed");
  const raw=outputText(result),d=parseModerationDecision(raw);if(!d)throw new Error("No valid moderation decision returned");
  const reason=d.reason;
  if(d.decision==="safe"){
   if(!canPublishAutomatically(d.decision, x.caption_pending_review===true)){
    await recordPending("Video passed visual screening; caption needs additional review. Post remains published.");
    return json(200,{status:"pending_review",post_published:true,reason:"caption_pending_review"});
   }
   const a=await fetchWithinBudget(base+"/rest/v1/media_assets?id=eq."+encodeURIComponent(asset),{method:"PATCH",headers:{...headers,"Content-Type":"application/json"},body:JSON.stringify({status:"approved",provider:"gemini-video-auto",reviewed_at:new Date().toISOString(),decision_reason:"Gemini automatic review: "+reason})});if(!a.ok)throw new Error("Could not save approval");return json(200,{status:"approved",post_published:true});
  }
  if(d.decision==="unsafe"){
   const p=await fetchWithinBudget(base+"/rest/v1/posts?id=eq."+encodeURIComponent(post),{method:"PATCH",headers:{...headers,"Content-Type":"application/json"},body:JSON.stringify({moderation_hidden:true})});if(!p.ok)throw new Error("Could not hide unsafe video");
   const a=await fetchWithinBudget(base+"/rest/v1/media_assets?id=eq."+encodeURIComponent(asset),{method:"PATCH",headers:{...headers,"Content-Type":"application/json"},body:JSON.stringify({status:"rejected",provider:"gemini-video-auto",reviewed_at:new Date().toISOString(),decision_reason:"Gemini automatic review: "+reason})});if(!a.ok)throw new Error("Could not save rejection");
   const n=await cleanupFetch(base+"/rest/v1/notifications",{method:"POST",headers:{...headers,"Content-Type":"application/json",Prefer:"return=minimal"},body:JSON.stringify({user_id:ownerId,actor_id:null,type:"moderation_removed",entity_type:"post",entity_id:post,message:"Your video was removed because it was found to contain inappropriate content."})}).catch(()=>null);
   if(!n?.ok)console.error("gemini_video_moderation_notification_failed");
   return json(200,{status:"rejected",removed:true,notified:Boolean(n?.ok)});
  }
  await recordPending("Automatic moderation needs another review: "+reason+". Post remains published.");return json(200,{status:"pending_review",post_published:true});
 }catch(e){const reason=e instanceof Error?e.message:"Unknown moderation error";await recordPending("Automatic moderation failed technically; post remains published: "+reason.slice(0,250));return json(200,{status:"published_review_unavailable",post_published:true});}
 finally{if(fileName)await cleanupFetch("https://generativelanguage.googleapis.com/v1beta/"+fileName,{method:"DELETE",headers:{"x-goog-api-key":key}}).catch(()=>undefined);}
});