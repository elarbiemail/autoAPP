package com.elarbi.omniiptv.data

/**
 * Page servie par le téléviseur (http://adresse-du-téléviseur:47860) : envoyer ou récupérer une sauvegarde,
 * envoyer une mise à jour (.apk), télécharger l'application installée sur le téléviseur.
 */
object WebPage {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun html(model: String, restore: Boolean, update: Boolean, version: String, apk: Boolean, adb: Boolean = false): String {
        val m = esc(model)
        val v = esc(version)
        val restoreBlock = if (restore) """
<h3>📥 Restaurer une sauvegarde sur ce téléviseur</h3>
<input id="f" type="file" accept=".json,.txt,application/json,text/plain">
<button id="b" type="button" onclick="sendBackup()">Envoyer la sauvegarde</button>
<div id="m" class="msg"></div>
<p class="note">Le téléviseur demande ensuite : tout remplacer (sources, listes, réglages) ou seulement ajouter les sources et les listes de favoris.</p>""" else ""
        val updateSection = if (update) """
<section><h2>⬆ Mettre à jour Omni IPTV sur ce téléviseur</h2>
<p class="note">Version installée : <b>$v</b></p>
<input id="u" type="file" accept=".apk,application/vnd.android.package-archive">
<button id="ub" type="button" onclick="sendApk()">Envoyer la mise à jour</button>
<div id="um" class="msg"></div>
<p class="note">Choisissez le fichier .apk de la nouvelle version (même variante : Google TV, téléphone ou TV sans Google / Denvel). Le téléviseur vérifie le fichier puis affiche l'installation : confirmez avec la télécommande.</p>
</section>""" else ""
        val apkSection = if (apk) """
<section><h2>📲 Installer Omni IPTV sur un autre appareil</h2>
<p class="note">Télécharge l'application installée sur ce téléviseur (version $v), par exemple pour un deuxième téléviseur.</p>
<button type="button" onclick="location.href='/apk'">Télécharger l'application</button>
</section>""" else ""
        val adbSection = if (adb) """
<section id="adb"><h2>🏠 Faire d'Omni IPTV l'écran d'accueil du téléviseur</h2>
<p class="note">1. Sur le téléviseur : Paramètres › Système › Options pour les développeurs › Débogage sans fil (activé) › « Associer l'appareil avec un code d'association ». <b>Laissez cette fenêtre ouverte.</b><br>
2. Saisissez ici le code à 6 chiffres et le port (les chiffres après les deux-points de « Adresse IP et port »).</p>
<label for="ac">Code d'association (6 chiffres)</label>
<input id="ac" class="code" type="text" inputmode="numeric" pattern="[0-9]*" maxlength="6" autocomplete="off" style="width:7.5em">
<label for="ap">Port d'association (facultatif)</label>
<input id="ap" class="code" type="text" inputmode="numeric" pattern="[0-9]*" maxlength="5" autocomplete="off" style="width:6em;letter-spacing:4px">
<label style="margin-top:14px"><input id="as" type="checkbox" checked> Si le téléviseur impose son lanceur, le mettre en veille (réversible)</label>
<button id="ab" type="button" onclick="adb(document.getElementById('as').checked?'strong':'soft')">Associer et faire d'Omni l'accueil</button>
<button type="button" style="background:#33414f;color:#fff" onclick="adb('undo')">Rétablir l'accueil d'origine</button>
<div id="am" class="msg"></div>
<p class="note">Déjà associé une fois ? Laissez le code vide : Omni se reconnecte (le débogage sans fil doit être activé).</p>
</section>""" else ""
        return """<!DOCTYPE html>
<html lang="fr"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Omni IPTV · $m</title>
<style>
body{font-family:system-ui,-apple-system,"Segoe UI",Roboto,Arial,sans-serif;background:#101418;color:#eee;margin:0;padding:16px}
main{max-width:560px;margin:auto}
h1{font-size:24px;margin:6px 0 2px}.sub{color:#9aa;margin:0 0 16px}
section{background:#1b2229;border-radius:14px;padding:16px 16px 12px;margin:0 0 16px}
h2{font-size:18px;margin:0 0 8px}h3{font-size:16px;margin:14px 0 8px;color:#dde}
label{display:block;margin:4px 0 6px;color:#bcc}
input.code{font-size:28px;letter-spacing:10px;width:6.5em;padding:8px;border-radius:8px;border:1px solid #456;background:#0d1115;color:#fff;text-align:center}
input[type=file]{width:100%;color:#ddd;font-size:16px}
button{margin-top:14px;font-size:17px;padding:13px 18px;border:0;border-radius:10px;background:#f28c28;color:#111;font-weight:700;width:100%}
button:disabled{opacity:.5}
.msg{white-space:pre-wrap;margin-top:12px;padding:10px 12px;border-radius:8px;display:none;line-height:1.4}
.ok{background:#173d24;display:block}.err{background:#4a1d1d;display:block}.wait{background:#24303b;display:block}
.note{color:#9aa;font-size:14px;line-height:1.4}
</style></head><body><main>
<h1>📺 Omni IPTV</h1><p class="sub">Téléviseur : $m · version $v</p>
<section>
<label for="c">Code affiché sur le téléviseur</label>
<input id="c" class="code" type="text" inputmode="numeric" pattern="[0-9]*" maxlength="4" autocomplete="off">
</section>
<section><h2>💾 Sauvegarde</h2>
$restoreBlock
<h3>Récupérer la sauvegarde de ce téléviseur</h3>
<button type="button" onclick="getBackup()">Télécharger la sauvegarde</button>
<div id="gm" class="msg"></div>
<p class="note">Sources, listes de favoris, réglages, reprises de lecture. Le fichier contient vos identifiants (comptes, portails MAC) : gardez-le pour vous.</p>
</section>
$adbSection
$updateSection
$apkSection
</main>
<script>
function show(id,t,k){var e=document.getElementById(id);e.textContent=t;e.className='msg '+k;}
function code(id){var c=document.getElementById('c').value.replace(/\s/g,'');
 if(!/^[0-9]{4}${'$'}/.test(c)){show(id,'Saisissez d\'abord, en haut de la page, le code à 4 chiffres affiché sur le téléviseur.','err');document.getElementById('c').focus();return null;}
 return c;}
var LOST="Le téléviseur ne répond pas : vérifiez que l'écran « Réseau » est toujours ouvert sur le téléviseur et que vous êtes sur le même réseau Wi-Fi.";
function post(path,body,type,c,btn,id){
 var x=new XMLHttpRequest();x.open('POST',path);
 x.setRequestHeader('Content-Type',type);x.setRequestHeader('X-Omni-Code',c);
 if(x.upload)x.upload.onprogress=function(e){if(e.lengthComputable){var p=Math.round(e.loaded*100/e.total);show(id,p<100?('Envoi : '+p+' %'):'Vérification par le téléviseur…','wait');}};
 x.onload=function(){btn.disabled=false;show(id,x.responseText||('Erreur '+x.status),x.status==200?'ok':'err');};
 x.onerror=function(){btn.disabled=false;show(id,LOST,'err');};
 x.send(body);}
function sendBackup(){
 var f=document.getElementById('f').files[0];var c=code('m');if(c==null)return;
 if(!f){show('m',"Choisissez d'abord le fichier de sauvegarde.",'err');return;}
 if(f.size>25000000){show('m','Fichier trop gros (25 Mo au plus).','err');return;}
 var b=document.getElementById('b');b.disabled=true;show('m','Lecture du fichier…','wait');
 var r=new FileReader();
 r.onerror=function(){b.disabled=false;show('m','Lecture du fichier impossible.','err');};
 r.onload=function(){post('/restore',r.result,'application/json; charset=utf-8',c,b,'m');};
 r.readAsText(f,'UTF-8');}
function sendApk(){
 var f=document.getElementById('u').files[0];var c=code('um');if(c==null)return;
 if(!f){show('um',"Choisissez d'abord le fichier .apk de la mise à jour.",'err');return;}
 if(!/\.apk${'$'}/i.test(f.name)){show('um','Ce fichier n\'est pas un .apk.','err');return;}
 var b=document.getElementById('ub');b.disabled=true;show('um','Envoi : 0 %','wait');
 post('/update',f,'application/vnd.android.package-archive',c,b,'um');}
function adb(mode){
 var c=document.getElementById('ac').value.replace(/\s/g,'');var p=document.getElementById('ap').value.replace(/\s/g,'');
 if(c&&!/^[0-9]{6}${'$'}/.test(c)){show('am','Le code d\'association fait 6 chiffres.','err');return;}
 var b=document.getElementById('ab');b.disabled=true;show('am','Association et configuration en cours… (jusqu\'à 30 secondes)','wait');
 var x=new XMLHttpRequest();x.open('POST','/adb');x.setRequestHeader('Content-Type','application/json; charset=utf-8');
 x.onload=function(){b.disabled=false;show('am',x.responseText||('Erreur '+x.status),x.status==200?'ok':'err');};
 x.onerror=function(){b.disabled=false;show('am',LOST,'err');};
 x.send(JSON.stringify({code:c,port:p,mode:mode}));}
function getBackup(){var c=code('gm');if(c==null)return;location.href='/backup?code='+c;}
</script>
</body></html>"""
    }
}
