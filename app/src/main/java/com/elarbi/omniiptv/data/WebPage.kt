package com.elarbi.omniiptv.data

/** Page servie par le téléviseur (http://adresse-du-téléviseur:47860) pour envoyer ou récupérer une sauvegarde. */
object WebPage {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun html(model: String, restore: Boolean): String {
        val m = esc(model)
        val restoreSection = if (restore) """
<section><h2>📥 Restaurer une sauvegarde sur ce téléviseur</h2>
<label for="f">1. Fichier de sauvegarde Omni IPTV (.json)</label>
<input id="f" type="file" accept=".json,.txt,application/json,text/plain">
<label for="c">2. Code affiché sur le téléviseur</label>
<input id="c" class="code" type="text" inputmode="numeric" pattern="[0-9]*" maxlength="4" autocomplete="off">
<button id="b" type="button" onclick="send()">Envoyer au téléviseur</button>
<div id="m" class="msg"></div>
<p class="note">Le téléviseur demande ensuite de confirmer : tout remplacer (sources, listes, réglages) ou seulement ajouter les sources et les listes de favoris.</p>
</section>""" else ""
        return """<!DOCTYPE html>
<html lang="fr"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Omni IPTV · $m</title>
<style>
body{font-family:system-ui,-apple-system,"Segoe UI",Roboto,Arial,sans-serif;background:#101418;color:#eee;margin:0;padding:16px}
main{max-width:560px;margin:auto}
h1{font-size:24px;margin:6px 0 2px}.sub{color:#9aa;margin:0 0 18px}
section{background:#1b2229;border-radius:14px;padding:16px 16px 12px;margin:0 0 16px}
h2{font-size:18px;margin:0 0 8px}
label{display:block;margin:12px 0 6px;color:#bcc}
input.code{font-size:26px;letter-spacing:10px;width:6.5em;padding:8px;border-radius:8px;border:1px solid #456;background:#0d1115;color:#fff;text-align:center}
input[type=file]{width:100%;color:#ddd;font-size:16px}
button{margin-top:16px;font-size:17px;padding:13px 18px;border:0;border-radius:10px;background:#f28c28;color:#111;font-weight:700;width:100%}
button:disabled{opacity:.5}
.msg{white-space:pre-wrap;margin-top:12px;padding:10px 12px;border-radius:8px;display:none;line-height:1.4}
.ok{background:#173d24;display:block}.err{background:#4a1d1d;display:block}.wait{background:#24303b;display:block}
.note{color:#9aa;font-size:14px;line-height:1.4}
</style></head><body><main>
<h1>📺 Omni IPTV</h1><p class="sub">Téléviseur : $m</p>
$restoreSection
<section><h2>💾 Récupérer la sauvegarde de ce téléviseur</h2>
<form action="/backup" method="get">
<label for="c2">Code affiché sur le téléviseur</label>
<input id="c2" name="code" class="code" type="text" inputmode="numeric" pattern="[0-9]*" maxlength="4" autocomplete="off">
<button type="submit">Télécharger la sauvegarde</button>
</form>
<p class="note">Sources, listes de favoris, réglages, reprises de lecture. Le fichier contient vos identifiants (comptes, portails MAC) : gardez-le pour vous, ne le publiez pas.</p>
</section>
</main>
<script>
function show(t,k){var e=document.getElementById('m');e.textContent=t;e.className='msg '+k;}
function send(){
 var f=document.getElementById('f').files[0];
 var c=document.getElementById('c').value.replace(/\s/g,'');
 if(!f){show("Choisissez d'abord le fichier de sauvegarde.",'err');return;}
 if(!/^[0-9]{4}${'$'}/.test(c)){show('Saisissez le code à 4 chiffres affiché sur le téléviseur.','err');return;}
 if(f.size>25000000){show('Fichier trop gros (25 Mo au plus).','err');return;}
 var b=document.getElementById('b');b.disabled=true;show('Envoi en cours…','wait');
 var r=new FileReader();
 r.onerror=function(){b.disabled=false;show('Lecture du fichier impossible.','err');};
 r.onload=function(){
  var x=new XMLHttpRequest();x.open('POST','/restore');
  x.setRequestHeader('Content-Type','application/json; charset=utf-8');
  x.setRequestHeader('X-Omni-Code',c);
  x.onload=function(){b.disabled=false;show(x.responseText||('Erreur '+x.status),x.status==200?'ok':'err');};
  x.onerror=function(){b.disabled=false;show("Le téléviseur ne répond pas : vérifiez que l'écran de réception est toujours ouvert sur le téléviseur et que vous êtes sur le même réseau Wi-Fi.",'err');};
  x.send(r.result);
 };
 r.readAsText(f,'UTF-8');
}
</script>
</body></html>"""
    }
}
