// DOM methods not supplied by older Android System WebView releases.
(function(){
 var proto=Element.prototype;
 function append(){for(var i=0;i<arguments.length;i++){var item=arguments[i];this.appendChild(item&&item.nodeType?item:document.createTextNode(String(item)));}}
 if(!proto.append)proto.append=append;
 if(!proto.replaceChildren)proto.replaceChildren=function(){while(this.firstChild)this.removeChild(this.firstChild);append.apply(this,arguments);};
 if(!Object.hasOwn)Object.hasOwn=function(o,k){return Object.prototype.hasOwnProperty.call(o,k);};
 if(!Object.entries)Object.entries=function(o){return Object.keys(o).map(function(k){return [k,o[k]];});};
 if(!Object.values)Object.values=function(o){return Object.keys(o).map(function(k){return o[k];});};
 if(!String.prototype.padStart)String.prototype.padStart=function(n,s){var a=String(this);s=s===undefined?' ':String(s);if(!s)return a;var b='';while(b.length<n-a.length)b+=s;return b.slice(0,Math.max(0,n-a.length))+a;};
 if(!HTMLFormElement.prototype.requestSubmit)HTMLFormElement.prototype.requestSubmit=function(){if(!this.checkValidity||this.checkValidity())this.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));};
 if(window.HTMLDialogElement&&!HTMLDialogElement.prototype.showModal){
   HTMLDialogElement.prototype.showModal=function(){this.setAttribute('open','');};
   HTMLDialogElement.prototype.close=function(){this.removeAttribute('open');this.dispatchEvent(new Event('close'));};
 }
})();
