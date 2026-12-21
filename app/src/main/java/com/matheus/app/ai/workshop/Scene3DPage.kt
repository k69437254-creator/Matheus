package com.matheus.app.ai.workshop

/**
 * The local page rendered inside the restricted scene WebView.
 *
 * Everything is served by the app itself under a virtual origin
 * ([ORIGIN]) through a whitelisted shouldInterceptRequest handler:
 * the page, its script, the validated scene JSON and the bundled
 * Three.js 0.180.0 module files from assets/three (see NOTICE.md
 * there for source + SHA-256). No runtime CDN, no external request
 * can succeed, and the CSP below forbids anything else anyway.
 * The only JS bridge surface is node-selected / ready / error.
 */
object Scene3DPage {
    const val ORIGIN = "https://matheux.local"
    const val PAGE_URL = "$ORIGIN/scene3d.html"

    /** Whitelisted routes; anything else is refused by the WebView. */
    enum class Route { PAGE, BOOT, SCRIPT, SCENE_JSON, SCENE_DATA, THREE_MODULE, THREE_CORE }

    fun routeFor(url: String): Route? = when (url) {
        PAGE_URL -> Route.PAGE
        "$ORIGIN/scene3d-boot.js" -> Route.BOOT
        "$ORIGIN/scene3d.js" -> Route.SCRIPT
        "$ORIGIN/scene.json" -> Route.SCENE_JSON
        "$ORIGIN/scene-data.js" -> Route.SCENE_DATA
        "$ORIGIN/three/three.module.min.js" -> Route.THREE_MODULE
        "$ORIGIN/three/three.core.min.js" -> Route.THREE_CORE
        else -> null
    }

    fun assetPath(route: Route): String? = when (route) {
        Route.THREE_MODULE -> "three/three.module.min.js"
        Route.THREE_CORE -> "three/three.core.min.js"
        else -> null
    }

    fun mimeType(route: Route): String = when (route) {
        Route.PAGE -> "text/html"
        Route.BOOT, Route.SCRIPT, Route.SCENE_DATA, Route.THREE_MODULE, Route.THREE_CORE ->
            "text/javascript"
        Route.SCENE_JSON -> "application/json"
    }

    val html: String = """
        <!DOCTYPE html>
        <html lang="ar" dir="rtl">
        <head>
        <meta charset="utf-8">
        <link rel="icon" href="data:,">
        <meta name="viewport" content="width=device-width, initial-scale=1, user-scalable=no">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; connect-src 'self'; img-src data:; base-uri 'none'; form-action 'none'">
        <style>
          html,body{margin:0;padding:0;height:100%;background:#07120e;overflow:hidden}
          #scene{position:absolute;inset:0;touch-action:none}
          canvas{display:block}
          #hint{position:absolute;bottom:6px;inset-inline-start:8px;color:#9db4a8;
            font:11px sans-serif;pointer-events:none}
        </style>
        </head>
        <body>
        <div id="scene"></div>
        <div id="hint">اسحب للتدوير • قرّب بإصبعين أو عجلة الفأرة • اضغط عقدة لعرض معلوماتها</div>
        <script src="/scene-data.js"></script>
        <script src="/scene3d-boot.js"></script>
        <script type="module" src="/scene3d.js"></script>
        </body>
        </html>
    """.trimIndent()

    // Classic-script watchdog: if the module script cannot even parse
    // on an old WebView (or WebGL init hangs), no ready/error would
    // ever fire and the card would spin forever. This reports a
    // load timeout so the UI falls back to the node list honestly.
    val bootScript: String = """
        window.__sceneReady = false;
        window.__sceneError = false;
        window.__fallbackActive = false;
        // Batch 15 root-cause fix: on old/weak WebViews Three.js
        // 0.180 may fail to parse or WebGL may be unavailable; the
        // card then only showed an error + node list. Now any such
        // failure (or a 20s stall) renders the SAME scene data as a
        // live rotating 2.5D canvas graph in-page — visible,
        // tappable, labelled — instead of a black screen.
        window.__sceneFallback = function (reason) {
          if (window.__sceneReady || window.__fallbackActive) return;
          window.__fallbackActive = true;
          if (window.__sceneData && window.__sceneData.nodes &&
              window.__sceneData.nodes.length) {
            drawFallback(window.__sceneData);
            return;
          }
          var xhr = new XMLHttpRequest();
          xhr.open('GET', '/scene.json', true);
          xhr.onreadystatechange = function () {
            if (xhr.readyState !== 4) return;
            var data = null;
            try { data = JSON.parse(xhr.responseText); } catch (e) {}
            if (!data || !data.nodes || !data.nodes.length) {
              window.__sceneError = true;
              if (window.MatheuxScene3D) {
                window.MatheuxScene3D.onError(
                  'js-' + String(reason || 'load').slice(0, 50));
              }
              return;
            }
            drawFallback(data);
          };
          xhr.onerror = function () {
            window.__sceneError = true;
            if (window.MatheuxScene3D) {
              window.MatheuxScene3D.onError('scene-json-failed');
            }
          };
          xhr.send();
        };
        function drawFallback(data) {
          var container = document.getElementById('scene');
          container.innerHTML = '';
          var canvas = document.createElement('canvas');
          container.appendChild(canvas);
          var ctx = canvas.getContext('2d');
          var nodes = data.nodes.slice(0, 60);
          var links = (data.links || []).slice(0, 120);
          var byId = {};
          nodes.forEach(function (n, i) {
            var pos;
            if (i === 0) { pos = { x: 0, y: 0, z: 0 }; }
            else {
              var t = (i - 0.5) / Math.max(1, nodes.length - 1);
              var y = 1 - 2 * t;
              var ring = Math.sqrt(Math.max(0, 1 - y * y));
              var a = i * 2.399963;
              var r = 6.4 + (i % 3) * 1.5;
              pos = { x: Math.cos(a) * ring * r, y: y * r * 0.62,
                      z: Math.sin(a) * ring * r };
            }
            byId[n.id] = { node: n, pos: pos, sx: 0, sy: 0, sr: 10 };
          });
          var COLORS = { TOPIC: '#c9a44c', AGENT: '#1dbe8b',
            COMPUTER: '#2e8f6e', TASK: '#7fd8b8', PLAN: '#e6c877',
            REPORT: '#f2efe6', FILE: '#9db4a8', EVIDENCE: '#ffd08a',
            TOOL: '#5fbf9a' };
          var theta = 0.6, selected = data.focus || null, dragging = false;
          var lastX = 0, moved = 0;
          window.__sceneSelect = function (id) { selected = id; };
          window.__sceneZoom = function () {};
          window.__sceneReset = function () { theta = 0.6; };
          function resize() {
            // Cap backing-store size: a full-screen canvas redrawn
            // every frame saturates weak GPUs / software renderers
            // (the CI emulator wedged under it). CSS size is
            // unchanged; the graph stays sharp enough at 720p.
            var cw = container.clientWidth || 300;
            var ch = container.clientHeight || 300;
            var k = Math.min(1, 720 / Math.max(cw, ch));
            canvas.width = Math.max(160, Math.round(cw * k));
            canvas.height = Math.max(160, Math.round(ch * k));
            canvas.style.width = cw + 'px';
            canvas.style.height = ch + 'px';
          }
          window.addEventListener('resize', resize); resize();
          canvas.addEventListener('pointerdown', function (e) {
            dragging = true; lastX = e.clientX; moved = 0;
          });
          canvas.addEventListener('pointermove', function (e) {
            if (!dragging) return;
            var dx = e.clientX - lastX; lastX = e.clientX;
            moved += Math.abs(dx); theta -= dx * 0.01;
          });
          canvas.addEventListener('pointerup', function (e) {
            dragging = false;
            if (moved >= 8) return;
            var rect = canvas.getBoundingClientRect();
            var mx = (e.clientX - rect.left) *
              canvas.width / Math.max(1, rect.width);
            var my = (e.clientY - rect.top) *
              canvas.height / Math.max(1, rect.height);
            var best = null, bestD = 1e9;
            Object.keys(byId).forEach(function (id) {
              var e2 = byId[id];
              var d = (e2.sx - mx) * (e2.sx - mx) +
                      (e2.sy - my) * (e2.sy - my);
              if (d < bestD) { bestD = d; best = id; }
            });
            if (best && bestD < 3600) {
              selected = best;
              if (window.MatheuxScene3D) {
                window.MatheuxScene3D.onNodeSelected(String(best));
              }
            }
          });
          var lastFrame = 0;
          function frame(now) {
            requestAnimationFrame(frame);
            // ~20 fps and paused while hidden: continuous
            // full-canvas redraws starve weak devices/emulators.
            if (document.hidden) return;
            if (now && now - lastFrame < 50) return;
            lastFrame = now || 0;
            if (!dragging) theta += 0.01;
            var w = canvas.width, h = canvas.height;
            var cx = w / 2, cy = h / 2;
            var scale = Math.min(w, h) / 21;
            ctx.fillStyle = '#07120e'; ctx.fillRect(0, 0, w, h);
            var cosT = Math.cos(theta), sinT = Math.sin(theta);
            Object.keys(byId).forEach(function (id) {
              var e2 = byId[id], p = e2.pos;
              var rx = p.x * cosT - p.z * sinT;
              var rz = p.x * sinT + p.z * cosT;
              var persp = 17 / Math.max(6, 17 - rz);
              e2.sx = cx + rx * scale * persp;
              e2.sy = cy - p.y * scale * persp;
              e2.sr = (id === selected ? 17 : 12) * persp;
              e2.depth = rz;
            });
            ctx.strokeStyle = 'rgba(201,164,76,0.38)';
            ctx.lineWidth = 1;
            links.forEach(function (l) {
              var a = byId[l.from], b = byId[l.to];
              if (!a || !b) return;
              ctx.beginPath(); ctx.moveTo(a.sx, a.sy);
              ctx.lineTo(b.sx, b.sy); ctx.stroke();
            });
            Object.keys(byId).sort(function (a, b) {
              return byId[a].depth - byId[b].depth;
            }).forEach(function (id) {
              var e2 = byId[id], n = e2.node;
              ctx.beginPath();
              ctx.arc(e2.sx, e2.sy, e2.sr, 0, 6.2832);
              ctx.fillStyle = COLORS[n.kind] || '#c9a44c'; ctx.fill();
              ctx.lineWidth = 2.5;
              ctx.strokeStyle = n.provenance === 'VERIFIED'
                ? '#c9a44c' : '#e0a458';
              ctx.stroke();
              var label = String(n.label || '');
              if (label.length > 22) label = label.slice(0, 22) + '…';
              ctx.font = 'bold 11px sans-serif';
              ctx.textAlign = 'center';
              var tw = ctx.measureText(label).width + 10;
              ctx.fillStyle = 'rgba(7,18,14,0.82)';
              ctx.fillRect(e2.sx - tw / 2, e2.sy - e2.sr - 20, tw, 15);
              ctx.fillStyle = '#f2efe6';
              ctx.fillText(label, e2.sx, e2.sy - e2.sr - 8);
            });
          }
          frame();
          window.__sceneReady = true;
          if (window.MatheuxScene3D) window.MatheuxScene3D.onReady();
        }
        window.addEventListener('error', function (e) {
          if (window.__sceneReady) return;
          window.__sceneFallback((e && e.message) || 'error');
        }, true);
        window.addEventListener('unhandledrejection', function (e) {
          if (window.__sceneReady) return;
          window.__sceneFallback(
            (e && e.reason && e.reason.message) || 'rejection');
        });
        // Stall guard: if Three.js has not produced a scene in 20s
        // on this device, show the fallback scene instead of a
        // black card; a later module load is ignored once ready.
        setTimeout(function () {
          if (!window.__sceneReady) {
            window.__sceneFallback('scene-load-timeout');
          }
        }, 20000);
    """.trimIndent()

    // Plain JS (no Kotlin string templates inside): deterministic
    // layout, manual orbit/pinch/wheel, raycast picking. Colours are
    // the workshop palette: dark green, gold, green; agent-provided
    // nodes are amber-ringed so provenance is visible in the scene.
    val script: String = """
        import * as THREE from '/three/three.module.min.js';

        const bridge = window.MatheuxScene3D || null;
        function fail(code) {
          if (window.__sceneFallback) { window.__sceneFallback(code); return; }
          window.__sceneError = true;
          if (bridge) bridge.onError(String(code).slice(0, 80));
        }

        if (window.__fallbackActive || window.__sceneReady) {
          throw new Error('fallback-active');
        }
        let renderer;
        try {
          const probe = document.createElement('canvas');
          if (!probe.getContext('webgl2') && !probe.getContext('webgl')) {
            throw new Error('webgl-unavailable');
          }
          renderer = new THREE.WebGLRenderer({ antialias: true });
        } catch (e) { fail('webgl-unavailable'); throw e; }

        const container = document.getElementById('scene');
        renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 1.5));
        renderer.setClearColor(0x07120e, 1);
        container.appendChild(renderer.domElement);

        const scene = new THREE.Scene();
        scene.fog = new THREE.Fog(0x07120e, 26, 60);
        const camera = new THREE.PerspectiveCamera(50, 1, 0.1, 120);
        scene.add(new THREE.AmbientLight(0xfff2d8, 0.85));
        const key = new THREE.DirectionalLight(0xc9a44c, 1.6);
        key.position.set(6, 10, 8); scene.add(key);
        const fill = new THREE.PointLight(0x1dbe8b, 60, 60);
        fill.position.set(-8, -4, 6); scene.add(fill);

        const KIND_COLOR = {
          TOPIC: 0xc9a44c, AGENT: 0x1dbe8b, COMPUTER: 0x2e8f6e,
          TASK: 0x7fd8b8, PLAN: 0xe6c877, REPORT: 0xf2efe6,
          FILE: 0x9db4a8, EVIDENCE: 0xffd08a, TOOL: 0x5fbf9a
        };

        function labelSprite(text, verified) {
          const canvas = document.createElement('canvas');
          canvas.width = 512; canvas.height = 112;
          const ctx = canvas.getContext('2d');
          ctx.fillStyle = 'rgba(7,18,14,0.78)';
          ctx.strokeStyle = verified ? '#c9a44c' : '#e0a458';
          ctx.lineWidth = 4;
          ctx.beginPath();
          if (ctx.roundRect) { ctx.roundRect(6, 18, 500, 76, 20); }
          else { ctx.rect(6, 18, 500, 76); }
          ctx.fill(); ctx.stroke();
          ctx.fillStyle = '#f2efe6';
          ctx.font = 'bold 40px sans-serif';
          ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
          let shown = text;
          while (ctx.measureText(shown).width > 470 && shown.length > 2) {
            shown = shown.slice(0, -2);
          }
          if (shown !== text) shown += '…';
          ctx.fillText(shown, 256, 58);
          const texture = new THREE.CanvasTexture(canvas);
          texture.colorSpace = THREE.SRGBColorSpace;
          const sprite = new THREE.Sprite(new THREE.SpriteMaterial({
            map: texture, transparent: true, depthWrite: false
          }));
          sprite.scale.set(2.6, 0.57, 1);
          return sprite;
        }

        function geometryFor(kind) {
          switch (kind) {
            case 'COMPUTER': return new THREE.BoxGeometry(0.85, 0.62, 0.62);
            case 'PLAN': return new THREE.OctahedronGeometry(0.55);
            case 'REPORT': return new THREE.CylinderGeometry(0.42, 0.42, 0.8, 24);
            case 'FILE': return new THREE.BoxGeometry(0.62, 0.8, 0.14);
            case 'EVIDENCE': return new THREE.TetrahedronGeometry(0.6);
            case 'TOOL': return new THREE.TorusGeometry(0.42, 0.16, 12, 28);
            case 'TASK': return new THREE.IcosahedronGeometry(0.5, 0);
            case 'TOPIC': return new THREE.SphereGeometry(0.72, 32, 24);
            default: return new THREE.SphereGeometry(0.52, 32, 24);
          }
        }

        const pickables = [];
        const nodeObjects = new Map();
        let selected = null;

        function select(id, notify) {
          if (selected && nodeObjects.has(selected)) {
            const prev = nodeObjects.get(selected);
            prev.mesh.scale.setScalar(1);
            prev.mesh.material.emissiveIntensity = 0.25;
          }
          selected = id;
          const entry = nodeObjects.get(id);
          if (entry) {
            entry.mesh.scale.setScalar(1.45);
            entry.mesh.material.emissiveIntensity = 1.1;
          }
          if (notify && bridge) bridge.onNodeSelected(String(id));
        }
        window.__sceneSelect = function (id) { select(id, false); };

        // Orbit state (manual: no extra controls module to bundle).
        let theta = 0.6, phi = 1.08, radius = 17;
        let targetTheta = theta, targetPhi = phi, targetRadius = radius;
        let autoRotate = true;
        window.__sceneZoom = function (factor) {
          autoRotate = false;
          targetRadius = Math.min(34, Math.max(7, targetRadius * factor));
        };
        window.__sceneReset = function () {
          targetTheta = 0.6; targetPhi = 1.08; targetRadius = 17;
        };

        const pointers = new Map();
        let pinchDistance = 0, moved = 0, downAt = 0;
        const el = renderer.domElement;
        el.addEventListener('pointerdown', function (e) {
          pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
          moved = 0; downAt = Date.now(); autoRotate = false;
          el.setPointerCapture(e.pointerId);
        });
        el.addEventListener('pointermove', function (e) {
          if (!pointers.has(e.pointerId)) return;
          const prev = pointers.get(e.pointerId);
          const dx = e.clientX - prev.x, dy = e.clientY - prev.y;
          pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
          if (pointers.size === 1) {
            moved += Math.abs(dx) + Math.abs(dy);
            targetTheta -= dx * 0.008;
            targetPhi = Math.min(2.7, Math.max(0.25, targetPhi - dy * 0.008));
          } else if (pointers.size === 2) {
            const pts = Array.from(pointers.values());
            const dist = Math.hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y);
            if (pinchDistance > 0 && dist > 0) {
              targetRadius = Math.min(34, Math.max(7,
                targetRadius * pinchDistance / dist));
            }
            pinchDistance = dist; moved += 10;
          }
        });
        function endPointer(e) {
          const wasTap = pointers.size === 1 && moved < 8 &&
            Date.now() - downAt < 400;
          pointers.delete(e.pointerId);
          if (pointers.size < 2) pinchDistance = 0;
          if (wasTap) pick(e.clientX, e.clientY);
        }
        el.addEventListener('pointerup', endPointer);
        el.addEventListener('pointercancel', endPointer);
        el.addEventListener('wheel', function (e) {
          e.preventDefault(); autoRotate = false;
          targetRadius = Math.min(34, Math.max(7,
            targetRadius * (e.deltaY > 0 ? 1.12 : 0.89)));
        }, { passive: false });

        const raycaster = new THREE.Raycaster();
        function pick(clientX, clientY) {
          const rect = el.getBoundingClientRect();
          const ndc = new THREE.Vector2(
            ((clientX - rect.left) / rect.width) * 2 - 1,
            -((clientY - rect.top) / rect.height) * 2 + 1
          );
          raycaster.setFromCamera(ndc, camera);
          const hits = raycaster.intersectObjects(pickables, false);
          if (hits.length > 0) select(hits[0].object.userData.nodeId, true);
        }

        function resize() {
          const w = container.clientWidth || 1;
          const h = container.clientHeight || 1;
          renderer.setSize(w, h);
          camera.aspect = w / h;
          camera.updateProjectionMatrix();
        }
        window.addEventListener('resize', resize);

        fetch('/scene.json').then(function (r) {
          if (!r.ok) throw new Error('scene-json-' + r.status);
          return r.json();
        }).then(function (data) {
          const nodes = Array.isArray(data.nodes) ? data.nodes.slice(0, 60) : [];
          const links = Array.isArray(data.links) ? data.links.slice(0, 120) : [];
          const positions = new Map();
          nodes.forEach(function (node, i) {
            let pos;
            if (i === 0) {
              pos = new THREE.Vector3(0, 0, 0);
            } else {
              // Deterministic fibonacci sphere, gently flattened.
              const t = (i - 0.5) / Math.max(1, nodes.length - 1);
              const y = 1 - 2 * t;
              const ring = Math.sqrt(Math.max(0, 1 - y * y));
              const angle = i * 2.399963;
              const r = 6.4 + (i % 3) * 1.5;
              pos = new THREE.Vector3(
                Math.cos(angle) * ring * r, y * r * 0.62,
                Math.sin(angle) * ring * r
              );
            }
            positions.set(node.id, pos);
            const verified = node.provenance === 'VERIFIED';
            const color = KIND_COLOR[node.kind] || 0xc9a44c;
            const material = new THREE.MeshStandardMaterial({
              color: color, roughness: 0.35, metalness: 0.55,
              emissive: color, emissiveIntensity: 0.25
            });
            const mesh = new THREE.Mesh(geometryFor(node.kind), material);
            mesh.position.copy(pos);
            mesh.userData.nodeId = node.id;
            scene.add(mesh); pickables.push(mesh);
            // Provenance ring: gold = app-verified, amber = agent-given.
            const ringMesh = new THREE.Mesh(
              new THREE.TorusGeometry(0.78, 0.035, 10, 40),
              new THREE.MeshBasicMaterial({
                color: verified ? 0xc9a44c : 0xe0a458
              })
            );
            ringMesh.position.copy(pos);
            ringMesh.rotation.x = Math.PI / 2.4;
            scene.add(ringMesh);
            const label = labelSprite(String(node.label || ''), verified);
            label.position.copy(pos).add(new THREE.Vector3(0, 1.05, 0));
            scene.add(label);
            nodeObjects.set(node.id, { mesh: mesh, ring: ringMesh });
          });
          const linePositions = [];
          links.forEach(function (link) {
            const a = positions.get(link.from);
            const b = positions.get(link.to);
            if (!a || !b) return;
            linePositions.push(a.x, a.y, a.z, b.x, b.y, b.z);
          });
          if (linePositions.length > 0) {
            const geo = new THREE.BufferGeometry();
            geo.setAttribute('position',
              new THREE.Float32BufferAttribute(linePositions, 3));
            scene.add(new THREE.LineSegments(geo,
              new THREE.LineBasicMaterial({
                color: 0xc9a44c, transparent: true, opacity: 0.38
              })));
          }
          // Subtle starfield floor of gold dust for depth.
          const dust = [];
          for (let i = 0; i < 260; i++) {
            const a = i * 2.399963, r = 9 + (i % 17);
            dust.push(Math.cos(a) * r, -6.5 + (i % 5) * 0.35, Math.sin(a) * r);
          }
          const dustGeo = new THREE.BufferGeometry();
          dustGeo.setAttribute('position',
            new THREE.Float32BufferAttribute(dust, 3));
          scene.add(new THREE.Points(dustGeo, new THREE.PointsMaterial({
            color: 0xc9a44c, size: 0.07, transparent: true, opacity: 0.55
          })));
          if (data.focus && nodeObjects.has(data.focus)) select(data.focus, false);
          resize();
          renderer.render(scene, camera);
          window.__sceneReady = true; if (bridge) bridge.onReady();
        }).catch(function (e) { fail(e && e.message ? e.message : 'load-failed'); });

        const clock = new THREE.Clock();
        let lastRender = 0;
        function animate(now) {
          requestAnimationFrame(animate);
          // Cap at ~30 fps and pause while hidden so a software
          // renderer / weak GPU is not saturated by the scene.
          if (document.hidden) { clock.getDelta(); return; }
          if (now && now - lastRender < 33) return;
          lastRender = now || 0;
          const dt = Math.min(clock.getDelta(), 0.05);
          if (autoRotate) targetTheta += dt * 0.12;
          theta += (targetTheta - theta) * 0.12;
          phi += (targetPhi - phi) * 0.12;
          radius += (targetRadius - radius) * 0.12;
          camera.position.set(
            radius * Math.sin(phi) * Math.sin(theta),
            radius * Math.cos(phi),
            radius * Math.sin(phi) * Math.cos(theta)
          );
          camera.lookAt(0, 0, 0);
          const t = clock.elapsedTime;
          nodeObjects.forEach(function (entry, id) {
            entry.mesh.rotation.y += dt * 0.5;
            entry.ring.rotation.z += dt * 0.4;
            if (id === selected) {
              const s = 1.45 + Math.sin(t * 4) * 0.07;
              entry.mesh.scale.setScalar(s);
            }
          });
          renderer.render(scene, camera);
        }
        resize();
        animate();
    """.trimIndent()
}
