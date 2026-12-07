/* Breathspace Android bridge (injected by the app before the page's own scripts).
   - navigator.vibrate  -> the phone's vibrator
   - screen stays on while an exercise runs (#phone.exercise-mode)
   - navigator.bluetooth -> the small Web Bluetooth subset the app uses for heart rate (Garmin "Broadcast heart rate") */
(function(){
  var N = window.BreathspaceNative; if(!N) return;
  document.documentElement.classList.add('inApp');

  // ---- vibration ----
  var vib = function(p){ try{ N.vibrate(JSON.stringify(p === undefined ? 0 : p)); return true; }catch(e){ return false; } };
  try{ Object.defineProperty(navigator, 'vibrate', {value: vib, configurable: true, writable: true}); }catch(e){}

  // ---- screen on during the exercise ----
  document.addEventListener('DOMContentLoaded', function(){
    var ph = document.getElementById('phone'); if(!ph) return;
    var on = null;
    var check = function(){ var x = ph.classList.contains('exercise-mode'); if(x !== on){ on = x; try{ N.keepScreenOn(x); }catch(e){} } };
    new MutationObserver(check).observe(ph, {attributes: true, attributeFilter: ['class']}); check();
  });

  // ---- Android back button: during an exercise ask to stop instead of closing (a page may define its own) ----
  window.__bsBack = function(){
    var ph = document.getElementById('phone'), sb = document.getElementById('stopBtn'), sc = document.getElementById('stopConfirm');
    if(ph && sb && ph.classList.contains('exercise-mode')){ if(!sc || sc.hidden) sb.click(); return true; }
    return false;
  };

  // ---- Web Bluetooth (heart rate only) ----
  if(!N.btRequest) return;
  var HRS = '0000180d-0000-1000-8000-00805f9b34fb', HRM = '00002a37-0000-1000-8000-00805f9b34fb';
  var pend = {}, dev = null;
  function target(o){
    var L = {};
    o.addEventListener = function(t, f){ (L[t] = L[t] || []).push(f); };
    o.removeEventListener = function(t, f){ L[t] = (L[t] || []).filter(function(x){ return x !== f; }); };
    o.dispatchEvent = function(ev){ (L[ev.type] || []).slice().forEach(function(f){ try{ f.call(o, ev); }catch(e){ setTimeout(function(){ throw e; }); } }); return true; };
    return o;
  }
  function err(name, msg){ var e = new Error(msg); e.name = name; return e; }
  function wait(k){ return new Promise(function(res, rej){ pend[k] = {res: res, rej: rej}; }); }
  function settle(k, ok, v){ var p = pend[k]; if(!p) return; delete pend[k]; if(ok) p.res(v); else p.rej(v); }
  var chr = target({uuid: HRM, value: null,
    startNotifications: function(){ var w = wait('notify'); N.btNotify(); return w.then(function(){ return chr; }); },
    stopNotifications: function(){ return Promise.resolve(chr); }
  });
  var svc = {uuid: HRS, isPrimary: true,
    getCharacteristic: function(u){ return /2a37|heart_rate_measurement/i.test(String(u)) ? Promise.resolve(chr) : Promise.reject(err('NotFoundError', 'No such characteristic')); }
  };
  function makeDevice(id, name){
    var d = target({id: id, name: name || null});
    var gatt = {device: d, connected: false,
      connect: function(){ var w = wait('connect'); N.btConnect(id); return w.then(function(){ gatt.connected = true; return gatt; }); },
      disconnect: function(){ try{ N.btDisconnect(); }catch(e){} },
      getPrimaryService: function(u){ return /180d|heart_rate/i.test(String(u)) ? Promise.resolve(svc) : Promise.reject(err('NotFoundError', 'No such service')); }
    };
    d.gatt = gatt; return d;
  }
  var bt = {
    getAvailability: function(){ return Promise.resolve(true); },
    requestDevice: function(opts){
      var w = wait('request'); N.btRequest(!!(opts && opts.acceptAllDevices));
      return w.then(function(info){ dev = makeDevice(info.id, info.name); return dev; });
    }
  };
  try{ Object.defineProperty(navigator, 'bluetooth', {value: bt, configurable: true}); }catch(e){}

  // Native -> page
  window.__bsBt = function(type, a, b){
    if(type === 'picked') settle('request', true, {id: a, name: b});
    else if(type === 'connected') settle('connect', true);
    else if(type === 'notifying') settle('notify', true);
    else if(type === 'value'){
      var n = a.length / 2, u = new Uint8Array(n);
      for(var i = 0; i < n; i++) u[i] = parseInt(a.substr(i * 2, 2), 16);
      chr.value = new DataView(u.buffer);
      chr.dispatchEvent({type: 'characteristicvaluechanged', target: chr});
    }
    else if(type === 'error'){ ['request', 'connect', 'notify'].forEach(function(k){ settle(k, false, err(a, b)); }); }
    else if(type === 'disconnected'){
      ['connect', 'notify'].forEach(function(k){ settle(k, false, err('NetworkError', 'Connection lost')); });
      if(dev && dev.gatt.connected){ dev.gatt.connected = false; dev.dispatchEvent({type: 'gattserverdisconnected', target: dev}); }
    }
  };
})();
