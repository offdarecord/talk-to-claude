package personal.cartalk.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import personal.cartalk.core.SimulatedPhone.Screen
import personal.cartalk.core.Talk.Phase

class ProjectListTest {
    private val clients = (1..15).map { "Client $it" }

    // ---- reading the list ----

    @Test fun `the whole list is read, from wherever it was left`() = drive {
        phone.projects = clients
        phone.firstRow = 6
        phone.show(Screen.PROJECT_LIST)
        list.update()
        assertTrue(list.state.value.updating)
        pass(40000)
        assertEquals(clients, names)
        assertEquals(clients, phone.listed.map { it.name })
        assertFalse(list.state.value.updating)
        assertEquals("", list.state.value.problem)
        assertEquals(0, phone.voicePresses)
    }

    @Test fun `it finds the list from a chat and from a project's page`() = drive {
        phone.tabsShown = true
        phone.show(Screen.CHAT)
        list.update()
        pass(10000)
        assertEquals(listOf("Boat plans"), names)
        phone.show(Screen.PROJECT)
        phone.projects = listOf("Boat plans", "Garden")
        pass(5000)
        list.update()
        pass(10000)
        assertEquals(listOf("Boat plans", "Garden"), names)
    }

    @Test fun `a full update takes away what is gone`() = drive {
        phone.projects = clients
        phone.show(Screen.PROJECT_LIST)
        list.update()
        pass(40000)
        phone.projects = clients - "Client 3"
        list.update()
        pass(40000)
        assertEquals(clients - "Client 3", names)
    }

    @Test fun `a list that never loads leaves the old one alone`() = drive {
        phone.show(Screen.PROJECT_LIST)
        list.update()
        pass(10000)
        phone.listsLoad = false
        list.update()
        pass(50000)
        assertEquals(listOf("Boat plans"), names)
        assertTrue(list.state.value.problem.isNotEmpty())
    }

    @Test fun `a new project is noticed when the list is open anyway`() = drive {
        phone.show(Screen.PROJECT_LIST)
        list.claudeChanged()
        pass(2000)
        phone.projects = listOf("New client", "Boat plans")
        list.claudeChanged()
        pass(5000)
        assertEquals(listOf("New client", "Boat plans"), names)
    }

    @Test fun `the car connecting updates it once, and not when the phone is locked`() = drive {
        phone.show(Screen.PROJECT_LIST)
        phone.locked = true
        list.carConnected()
        pass(20000)
        assertEquals(emptyList<String>(), names)
        phone.locked = false
        list.carConnected()
        pass(20000)
        assertEquals(listOf("Boat plans"), names)
        phone.projects = emptyList()
        list.carConnected()
        pass(6000)
        assertFalse(list.state.value.updating)
    }

    @Test fun `starting to talk ends an update`() = drive {
        phone.projects = clients
        phone.show(Screen.PROJECT_LIST)
        list.update()
        pass(1000)
        startTalking()
        assertTrue(talking)
        assertFalse(list.state.value.updating)
        assertEquals("", list.state.value.problem)
        assertEquals(emptyList<String>(), names)
    }

    // ---- talking in a project from it ----

    @Test fun `a project far down the list is found by name`() = drive {
        phone.projects = clients
        phone.show(Screen.PROJECT_LIST)
        talk.start(fresh = true, Project.listed("Client 14"))
        pass(23000)
        assertTrue(talking)
        assertEquals("Client 14", phone.openedRow)
        assertEquals(Screen.PROJECT, phone.voiceStartedFrom)
        assertEquals("Client 14", talk.state.value.project?.name)
    }

    @Test fun `another project's page is left first`() = drive {
        phone.projects = listOf("Boat plans", "Garden")
        phone.show(Screen.PROJECT)
        talk.start(fresh = true, Project.listed("Garden"))
        pass(15000)
        assertTrue(talking)
        assertEquals("Garden", phone.openedRow)
    }

    @Test fun `a page that loads slowly isn't left again`() = drive {
        phone.pageLoadTime = 4000
        phone.show(Screen.PROJECT_LIST)
        talk.start(fresh = true, Project.listed("Boat plans"))
        pass(15000)
        assertTrue(talking)
        assertEquals(0, phone.backs)
    }

    @Test fun `an older project starts a new session`() = drive {
        phone.projectsHaveThreads = false
        phone.show(Screen.PROJECT_LIST)
        talk.start(fresh = true, Project.listed("Boat plans"))
        pass(15000)
        assertTrue(talking)
        assertEquals(1, phone.sessionPresses)
    }

    @Test fun `a project that is gone says so and starts nothing`() = drive {
        phone.projects = clients
        phone.show(Screen.PROJECT_LIST)
        talk.start(fresh = true, Project.listed("Client 1x"))
        pass(30000)
        assertEquals(Phase.PROBLEM, phase)
        assertTrue(detail, "Refresh the list" in detail)
        assertEquals(0, phone.voicePresses)
        assertNull(phone.openedRow)
    }

    // ---- the rows ----

    @Test fun `names are read from rows, commas and all`() {
        fun names(vararg labels: String): List<String>? {
            val root = UiNode(right = 1080, bottom = 2404)
            root.add(UiNode(label = "Search projects", clickable = true, left = 779, top = 183, right = 911, bottom = 315))
            labels.forEachIndexed { i, label ->
                root.add(UiNode(label = label, clickable = true, top = 600 + i * 100, right = 1000, bottom = 700 + i * 100))
            }
            return ClaudeScreen(listOf(root)).projectList?.names
        }
        assertEquals(
            listOf("Garden", "Smith, Jones", "Side project, Inc", "Roof"),
            names(
                "Garden, Pinned, Private project, Just now", "Smith, Jones, Private project, 4 days ago",
                "Side project, Inc, Pinned, Shared project, 1 hour ago", "Roof, Private project", "New project", "Chat",
            ),
        )
        assertNull(ClaudeScreen(listOf(UiNode(label = "Garden, Private project", clickable = true))).projectList)
    }

    @Test fun `listed projects survive saving and have no link`() {
        val project = Project.listed("Été & co")
        assertEquals(listOf(project), Project.load(Project.save(listOf(project))))
        assertTrue(project.listed)
        assertNull(project.link)
        assertEquals(project, Project.listed(" Été  & co"))
    }
}
