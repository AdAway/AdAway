package org.adaway.vpn.worker;

import static org.adaway.db.entity.HostsSource.USER_SOURCE_ID;
import static org.adaway.vpn.worker.VpnExcludedAppsLiveRoutingInstrumentedTest.evidence;
import static org.junit.Assert.*;

import android.net.LinkProperties;
import android.net.Network;

import org.adaway.AdAwayApplication;
import org.adaway.db.AppDatabase;
import org.adaway.db.entity.HostEntry;
import org.adaway.db.entity.HostListItem;
import org.adaway.db.entity.ListType;
import org.adaway.db.entity.RuleKind;
import org.adaway.model.adblocking.AdBlockModel;
import org.adaway.model.vpn.VpnModel;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.DClass;
import org.xbill.DNS.Flags;
import org.xbill.DNS.Message;
import org.xbill.DNS.Name;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.Section;
import org.xbill.DNS.Type;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;

/** Independent controls, never substitutes for an unbound lookup from a probe UID. */
final class VpnExclusionDnsDiagnostics {
    private VpnExclusionDnsDiagnostics() {}

    static void assertRule(AdAwayApplication app, AppDatabase db, int id, String host, String redirect) {
        HostListItem row = db.hostsListItemDao().getById(id);
        evidence("USER row id=" + id + " expectedHost=" + host + " actual=" + (row == null ? "missing" :
                row.getHost() + " source=" + row.getSourceId() + " enabled=" + row.isEnabled()
                        + " kind=" + row.getKind() + " type=" + row.getType() + " target=" + row.getRedirection()));
        assertNotNull("Missing inserted USER row", row);
        assertEquals(id, row.getId());
        assertEquals(USER_SOURCE_ID, row.getSourceId());
        assertTrue(row.isEnabled());
        assertEquals(host, row.getHost());
        assertEquals(RuleKind.EXACT, row.getKind());
        assertEquals(ListType.REDIRECTED, row.getType());
        assertEquals(redirect, row.getRedirection());

        // Use the application's model, as DnsPacketProxy does. Do not clear or replace its cache.
        AdBlockModel model = app.getAdBlockModel();
        assertTrue("Unexpected rule model: " + model, model instanceof VpnModel);
        HostEntry entry = ((VpnModel) model).getEntry(host);
        evidence("VpnModel.getEntry(" + host + ")=" + (entry == null ? "missing" :
                entry.getHost() + " kind=" + entry.getKind() + " type=" + entry.getType()
                        + " target=" + entry.getRedirection()));
        assertNotNull("VPN model did not resolve the USER redirect", entry);
        assertEquals(host, entry.getHost());
        assertEquals(RuleKind.EXACT, entry.getKind());
        assertEquals(ListType.REDIRECTED, entry.getType());
        assertEquals(redirect, entry.getRedirection());
    }

    static void assertTunnelUdp(Network tunnel, LinkProperties link, String host,
                                String redirect) throws Exception {
        assertNotNull("Lost tunnel link before UDP control", link);
        assertFalse("Tunnel has no advertised DNS", link.getDnsServers().isEmpty());
        InetAddress alias = link.getDnsServers().get(0);
        evidence("Tunnel control net=" + tunnel + " link=" + link);
        assertTrue("No tunnel route to advertised DNS " + alias, link.getRoutes().stream()
                .anyMatch(route -> route.getDestination().contains(alias)));
        Message query = Message.newQuery(Record.newRecord(Name.fromString(host + "."), Type.A, DClass.IN));
        byte[] wire = query.toWire();
        // Bind only this diagnostic socket, not the owner process or either client's resolver.
        try (DatagramSocket socket = new DatagramSocket()) {
            tunnel.bindSocket(socket);
            socket.setSoTimeout(5_000);
            socket.connect(alias, 53);
            evidence("UDP/53 bound-to-tunnel tx id=" + query.getHeader().getID() + " host=" + host
                    + " local=" + socket.getLocalSocketAddress() + " peer=" + socket.getRemoteSocketAddress());
            socket.send(new DatagramPacket(wire, wire.length));
            byte[] buf = new byte[4096];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            socket.receive(packet);
            Message reply = new Message(Arrays.copyOf(buf, packet.getLength()));
            Record[] answers = reply.getSectionArray(Section.ANSWER);
            evidence("UDP/53 bound-to-tunnel rx id=" + reply.getHeader().getID() + " peer="
                    + packet.getSocketAddress() + " question=" + reply.getQuestion() + " rcode="
                    + reply.getRcode() + " answers=" + Arrays.toString(answers));
            assertEquals(alias, packet.getAddress());
            assertEquals(53, packet.getPort());
            assertTrue(reply.getHeader().getFlag(Flags.QR));
            assertFalse(reply.getHeader().getFlag(Flags.TC));
            assertEquals(query.getHeader().getID(), reply.getHeader().getID());
            assertEquals(query.getHeader().getOpcode(), reply.getHeader().getOpcode());
            assertEquals(1, reply.getHeader().getCount(Section.QUESTION));
            assertEquals(query.getQuestion(), reply.getQuestion());
            assertEquals(Rcode.NOERROR, reply.getRcode());
            assertEquals("Expected one tunnel A redirect", 1, answers.length);
            assertTrue(answers[0] instanceof ARecord);
            assertEquals(query.getQuestion().getName(), answers[0].getName());
            assertEquals(DClass.IN, answers[0].getDClass());
            assertEquals(redirect, ((ARecord) answers[0]).getAddress().getHostAddress());
        }
    }
}
