/* Phone-app bridge: gives the page the same AI, voice and mic helpers it gets inside Claude. */
(function(){
  var A=window.GVAndroid;if(!A)return;
  var cbs={},n=0,micCb={f:null,s:null};
  window.__gvAi=function(id,ok,t){var c=cbs[id];if(!c)return;delete cbs[id];ok?c.res({text:t,truncated:false}):c.rej({message:t})};
  window.__gvVoice=function(t){if(micCb.f)micCb.f({text:t})};
  window.__gvVoiceEnd=function(){if(micCb.s)micCb.s({state:'idle',reason:'stopped'})};
  function sample(p){return new Promise(function(res,rej){var id='r'+(++n);cbs[id]={res:res,rej:rej};
    A.aiAsk(id,typeof p==='string'?p:p.map(function(m){return m.content}).join('\n\n'))})}
  window.claude={use:function(name){
    if(name==='sample')return Promise.resolve(A.hasKey()?sample:null);
    if(name==='tts')return Promise.resolve({speak:function(t){A.speak(String(t));return Promise.resolve()},stop:function(){A.stopSpeak()},onState:function(){}});
    if(name==='dictation')return Promise.resolve({
      start:function(){if(micCb.s)micCb.s({state:'listening'});A.listen('te-IN');return Promise.resolve()},
      stop:function(){return Promise.resolve()},
      onFinal:function(f){micCb.f=f},onPartial:function(){},onState:function(f){micCb.s=f}});
    return Promise.resolve(null);
  }};
})();
