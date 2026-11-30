/* Added by the TV in front of the phone page when Luma speaks another language (Remote.localize). D maps English
   texts to translations (a plural is an object of CLDR forms), LANG is the language. Texts that the page shows are
   swapped as they appear, the page's own code included; T and TP format texts the page builds from parts. */
(function(){
  var P=[];
  function quote(s){return s.replace(/[.*+?^$()|[\]\\]/g,'\\$&')}
  for(var k in D)if(typeof D[k]==='string'&&/\{\d\}/.test(k))P.push([new RegExp('^'+quote(k).replace(/\{\d\}/g,'(.+?)')+'$'),D[k]]);
  function fill(s,a){return s.replace(/\{(\d)\}/g,function(m,i){return a[+i]!==undefined?a[+i]:m})}
  function tr(s){
    var t=s.trim();if(!t)return s;var v=D[t];
    if(typeof v!=='string'){v=null;for(var i=0;i<P.length&&v==null;i++){var m=t.match(P[i][0]);if(m)v=fill(P[i][1],m.slice(1))}}
    return v==null?s:s.replace(t,v);
  }
  window.T=function(p){var v=D[p];return fill(typeof v==='string'?v:p,[].slice.call(arguments,1))};
  window.TP=function(n,one,other){
    var v=D[other],s;
    if(v&&typeof v==='object'){var c='other';try{c=new Intl.PluralRules(LANG).select(n)}catch(e){}s=v[c]||v.other}
    else s=typeof v==='string'?v:(n===1?one:other);
    return s.replace('{0}',n);
  };
  var A=['aria-label','placeholder','title'];
  function walk(n){
    if(n.nodeType===3){var x=tr(n.nodeValue);if(x!==n.nodeValue)n.nodeValue=x;return}
    if(n.nodeType!==1||n.tagName==='SCRIPT'||n.tagName==='STYLE')return;
    for(var j=0;j<A.length;j++){var a=n.getAttribute(A[j]);if(a){var y=tr(a);if(y!==a)n.setAttribute(A[j],y)}}
    for(var c=n.firstChild;c;c=c.nextSibling)walk(c);
  }
  new MutationObserver(function(ms){for(var i=0;i<ms.length;i++){var m=ms[i];
    if(m.type==='childList')for(var j=0;j<m.addedNodes.length;j++)walk(m.addedNodes[j]);else walk(m.target)}})
    .observe(document.documentElement,{subtree:true,childList:true,characterData:true,attributes:true,attributeFilter:A});
  document.addEventListener('DOMContentLoaded',function(){document.title=tr(document.title)});
})();
