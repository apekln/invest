// Standalone files retain their original content and can rejoin the workbench.
(() => {
  const page = location.pathname.split('/').pop().replace(/\.html$/,'');
  if(window.parent === window){
    const back = document.createElement('a');
    back.href = 'workbench.html#'+page;
    back.textContent = '← 在 Invest 工作台打开';
    back.style.cssText = 'display:block;padding:10px 4%;background:#164d41;color:white;text-decoration:none;font-size:14px';
    document.body.prepend(back);
    return;
  }
  document.querySelector('header').hidden = true;
  document.addEventListener('click',event=>{
    const a = event.target.closest('a[href$=".html"]');
    if(!a || event.metaKey || event.ctrlKey || event.shiftKey) return;
    event.preventDefault();
    window.parent.postMessage({investPage:a.getAttribute('href').slice(0,-5)},'*');
  });
})();
