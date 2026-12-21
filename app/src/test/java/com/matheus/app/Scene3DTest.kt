package com.matheus.app

import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.RichCard
import com.matheus.app.ai.workshop.RichCardParser
import com.matheus.app.ai.workshop.RichCardType
import com.matheus.app.ai.workshop.Scene3DBuilder
import com.matheus.app.ai.workshop.Scene3DData
import com.matheus.app.ai.workshop.Scene3DPage
import com.matheus.app.ai.workshop.Scene3DValidator
import com.matheus.app.ai.workshop.SceneKind
import com.matheus.app.ai.workshop.SceneNodeKind
import com.matheus.app.ai.workshop.SceneProvenance
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Scene3DTest {

    private fun customSceneJson(nodes: String, links: String = "[]"): JSONObject =
        JSONObject(
            """{"kind":"CUSTOM","nodes":$nodes,"links":$links}"""
        )

    @Test fun workshopSceneCardParsesNestedJsonAndStripsBlock() {
        val reply = "هذا مشهد الورشة يا آرام.\n```card\n" +
            """{"type":"SCENE_3D","title":"مشهد الورشة","scene":{"kind":"WORKSHOP"}}""" +
            "\n```"
        val (text, card) = RichCardParser.parse(reply)
        assertEquals("هذا مشهد الورشة يا آرام.", text)
        assertNotNull(card)
        assertEquals(RichCardType.SCENE_3D, card!!.type)
        assertEquals(SceneKind.WORKSHOP, card.scene!!.kind)
        // Round-trip through persistence JSON keeps the scene.
        val restored = RichCard.fromJson(card.toJson())
        assertEquals(SceneKind.WORKSHOP, restored!!.scene!!.kind)
    }

    @Test fun customSceneIsForcedAgentProvenance() {
        val scene = Scene3DData.fromJson(
            customSceneJson(
                """[{"id":"a","label":"خطة","kind":"PLAN",""" +
                    """"provenance":"VERIFIED","progress":40},""" +
                    """{"id":"b","label":"دليل","kind":"EVIDENCE"}]""",
                """[{"from":"a","to":"b","label":"يستند إلى"}]"""
            )
        )
        assertNotNull(scene)
        assertTrue(scene!!.nodes.all { it.provenance == SceneProvenance.AGENT })
        assertEquals(40, scene.nodes[0].progressPercent)
        assertEquals(1, scene.links.size)
    }

    @Test fun invalidScenesAreRejectedWholesale() {
        // Scene card without a scene, or with a broken one.
        assertNull(
            RichCardParser.parse(
                "```card\n{\"type\":\"SCENE_3D\",\"title\":\"x\"}\n```"
            ).second
        )
        // WORKSHOP scenes may not smuggle agent nodes in as "verified".
        assertNull(
            Scene3DData.fromJson(
                JSONObject(
                    """{"kind":"WORKSHOP","nodes":[{"id":"a","label":"x"}]}"""
                )
            )
        )
        // Unknown field (e.g. raw html) anywhere rejects the scene.
        assertNull(
            Scene3DData.fromJson(
                customSceneJson(
                    """[{"id":"a","label":"x","html":"<script>1</script>"}]"""
                )
            )
        )
        // Markup in a label, duplicate ids, dangling/self links,
        // unknown agentId and out-of-range progress all reject.
        assertNull(
            Scene3DData.fromJson(
                customSceneJson("""[{"id":"a","label":"<b>x</b>"}]""")
            )
        )
        assertNull(
            Scene3DData.fromJson(
                customSceneJson(
                    """[{"id":"a","label":"x"},{"id":"a","label":"y"}]"""
                )
            )
        )
        assertNull(
            Scene3DData.fromJson(
                customSceneJson(
                    """[{"id":"a","label":"x"}]""",
                    """[{"from":"a","to":"ghost"}]"""
                )
            )
        )
        assertNull(
            Scene3DData.fromJson(
                customSceneJson(
                    """[{"id":"a","label":"x"}]""",
                    """[{"from":"a","to":"a"}]"""
                )
            )
        )
        assertNull(
            Scene3DData.fromJson(
                customSceneJson(
                    """[{"id":"a","label":"x","agentId":"nobody"}]"""
                )
            )
        )
        assertNull(
            Scene3DData.fromJson(
                customSceneJson(
                    """[{"id":"a","label":"x","progress":140}]"""
                )
            )
        )
        // Count limits: 61 nodes / 121 links.
        val manyNodes = (0..60).joinToString(",", "[", "]") {
            """{"id":"n$it","label":"عقدة $it"}"""
        }
        assertNull(Scene3DData.fromJson(customSceneJson(manyNodes)))
        val twoNodes = """[{"id":"a","label":"x"},{"id":"b","label":"y"}]"""
        val manyLinks = (0..120).joinToString(",", "[", "]") {
            """{"from":"a","to":"b","label":"$it"}"""
        }
        assertNull(Scene3DData.fromJson(customSceneJson(twoNodes, manyLinks)))
        // Overlong label is rejected, not truncated.
        assertNull(
            Scene3DData.fromJson(
                customSceneJson(
                    """[{"id":"a","label":"${"x".repeat(81)}"}]"""
                )
            )
        )
    }

    @Test fun builderUsesRealAvailabilityAndConversationArtifacts() {
        val leader = WorkshopAgents.all.first()
        val availability = WorkshopAgents.all.map { agent ->
            AgentAvailability(
                agent,
                if (agent.id == leader.id) ApiKeyVault.KeyState.SAVED
                else ApiKeyVault.KeyState.MISSING,
                model = "model-${agent.id}"
            )
        }
        val messages = listOf(
            WorkshopMessage(authorId = "user", text = "ابدأوا"),
            WorkshopMessage(
                authorId = leader.id, text = "التقرير جاهز",
                richCard = RichCard(
                    RichCardType.REPORT, "تقرير الفحص",
                    body = "وجدنا نتيجة حقيقية", progressPercent = 100
                )
            )
        )
        val scene = Scene3DBuilder.fromWorkshop(
            availability, messages, authorId = leader.id
        )
        assertTrue(Scene3DValidator.validate(scene))
        assertTrue(scene.nodes.size <= Scene3DValidator.MAX_NODES)
        assertTrue(scene.links.size <= Scene3DValidator.MAX_LINKS)
        val leaderNode = scene.node("agent-${leader.id}")!!
        assertEquals(SceneProvenance.VERIFIED, leaderNode.provenance)
        assertEquals("جاهز بمفتاح", leaderNode.status)
        assertTrue(leaderNode.detail.contains("model-${leader.id}"))
        val other = WorkshopAgents.all[1]
        assertEquals("لا مفتاح", scene.node("agent-${other.id}")!!.status)
        assertNotNull(scene.node("computer-${leader.id}"))
        assertEquals("agent-${leader.id}", scene.focusNodeId)
        // The report card exists (real) but its content stays agent-given.
        val report = scene.nodes.first { it.kind == SceneNodeKind.REPORT }
        assertEquals(SceneProvenance.AGENT, report.provenance)
        assertEquals(leader.id, report.agentId)
        assertTrue(
            scene.links.any {
                it.fromId == "agent-${leader.id}" && it.toId == report.id
            }
        )
        // Unknown availability is labelled honestly, never invented.
        val unknown = Scene3DBuilder.fromWorkshop(emptyList(), emptyList())
        assertEquals(
            "غير معروف",
            unknown.node("agent-${leader.id}")!!.status
        )
    }

    @Test fun resolveBuildsWorkshopSceneAndKeepsCustomScene() {
        val workshopCard = RichCard(
            RichCardType.SCENE_3D, "مشهد",
            scene = Scene3DData(kind = SceneKind.WORKSHOP)
        )
        val resolved = Scene3DBuilder.resolve(
            workshopCard, emptyList(), emptyList()
        )
        assertTrue(resolved.nodes.isNotEmpty())
        assertTrue(
            resolved.nodes.any { it.provenance == SceneProvenance.VERIFIED }
        )
        val custom = Scene3DData.fromJson(
            customSceneJson("""[{"id":"a","label":"موضوع"}]""")
        )!!
        val customCard = RichCard(
            RichCardType.SCENE_3D, "مشهد مخصص", scene = custom
        )
        assertEquals(
            custom,
            Scene3DBuilder.resolve(customCard, emptyList(), emptyList())
        )
    }

    @Test fun fingerprintIsStableAndContentSensitive() {
        val a = Scene3DData.fromJson(
            customSceneJson("""[{"id":"a","label":"x"}]""")
        )!!
        val b = Scene3DData.fromJson(
            customSceneJson("""[{"id":"a","label":"x"}]""")
        )!!
        val c = Scene3DData.fromJson(
            customSceneJson("""[{"id":"a","label":"y"}]""")
        )!!
        assertEquals(a.fingerprint(), b.fingerprint())
        assertFalse(a.fingerprint() == c.fingerprint())
    }

    @Test fun pageIsLocalOnlyWithStrictCspAndWhitelistedRoutes() {
        assertTrue(Scene3DPage.html.contains("Content-Security-Policy"))
        assertTrue(Scene3DPage.html.contains("default-src 'none'"))
        assertFalse(Scene3DPage.html.contains("http://"))
        assertFalse(Scene3DPage.html.contains("cdn"))
        assertTrue(
            Scene3DPage.script.contains(
                "from '/three/three.module.min.js'"
            )
        )
        assertFalse(Scene3DPage.script.contains("https://"))
        assertEquals(
            Scene3DPage.Route.PAGE,
            Scene3DPage.routeFor(Scene3DPage.PAGE_URL)
        )
        assertEquals(
            Scene3DPage.Route.THREE_CORE,
            Scene3DPage.routeFor(
                "https://matheux.local/three/three.core.min.js"
            )
        )
        // Nothing external or unlisted is ever served.
        assertNull(Scene3DPage.routeFor("https://example.com/three.js"))
        assertNull(Scene3DPage.routeFor("https://matheux.local/secret"))
        assertNull(
            Scene3DPage.routeFor("file:///android_asset/three/x.js")
        )
    }

    @Test fun promptDocumentsSceneCardHonestly() {
        val spec = RichCardParser.specForPrompt()
        assertTrue(spec.contains("SCENE_3D"))
        assertTrue(spec.contains("WORKSHOP"))
        assertTrue(spec.contains("60 عقدة"))
    }
}
