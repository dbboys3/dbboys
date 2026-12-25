package com.dbboys.infra.ai;

import com.dbboys.model.SshConnect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

public class SshReadOnlyToolsTest {

    @Test
    public void allowsTypicalReadOnlyDiagnostics() {
        String[] allowed = {
                "df -h",
                "free -m && uname -a",
                "ps -ef | grep java | grep -v grep",
                "tail -n 200 /var/log/messages 2>&1",
                "grep -i 'error\\|for update' /var/log/app.log | tail -n 50",
                "cat \"/etc/my conf/nginx.conf\"",
                "systemctl status nginx",
                "systemctl --no-pager list-units --type=service",
                "top -b -n 1 -o %CPU | head -n 20",
                "ss -tulpn",
                "crontab -l",
                "crontab -u root -l",
                "rpm -qa | grep mysql",
                "dpkg -l | grep libaio",
                "iptables -L -n",
                "curl -s http://127.0.0.1:8080/health",
                "awk '{print $1, $2}' /var/log/access.log",
                "tar -tf backup.tar | head -n 20",
                "zcat /var/log/app.log.gz | grep timeout | head -n 20"
        };
        for (String cmd : allowed) {
            Assert.assertNull(SshReadOnlyTools.rejectReason(cmd), "should allow: " + cmd + " -> " + SshReadOnlyTools.rejectReason(cmd));
        }
    }

    @Test
    public void rejectsWritesBypassesAndDangerousCommands() {
        String[] rejected = {
                "rm -rf /tmp/a",
                "ls -la > /tmp/list.txt",
                "echo hacked >> /etc/passwd",
                "cat a.txt | tee /etc/hosts",
                "cp a.txt b.txt",
                "sed -i 's/a/b/' /etc/hosts",
                "awk '{system(\"rm -rf /tmp/x\")}' log",
                "awk '{print $1 > \"/tmp/out\"}' log",
                "sh -c 'rm -rf /tmp/x'",
                "bash -c \"rm a\"",
                "find / -name tmp -delete",
                "find / -name x | xargs rm -f",
                "python3 -c \"import os; os.remove('a')\"",
                "kill -9 1234",
                "pkill java",
                "systemctl restart nginx",
                "systemctl --no-pager stop oracle",
                "service mysql start",
                "reboot",
                "shutdown -h now",
                "tail -f /var/log/syslog",
                "tail --follow=name /var/log/syslog",
                "crontab -r",
                "yum install htop",
                "rpm -ivh pkg.rpm",
                "iptables -F",
                "ip link set eth0 down",
                "curl -X DELETE http://localhost/api/1",
                "curl -d 'a=1' http://localhost/api",
                "wget http://example.com/a.tar.gz",
                "mysql -e 'DROP DATABASE test'",
                "echo `id`",
                "echo $(whoami)",
                "python3 script.py",
                "tar -xvf data.tar",
                "tar -czf backup.tar.gz /data"
        };
        for (String cmd : rejected) {
            Assert.assertNotNull(SshReadOnlyTools.rejectReason(cmd), "should reject: " + cmd);
        }
    }

    @Test
    public void matchesSshConnectionByIdExactNameAndUniquePartial() {
        SshConnect a = new SshConnect("生产DB服务器");
        a.setId(10);
        a.setHost("192.168.1.10");
        SshConnect b = new SshConnect("测试DB服务器");
        b.setId(20);
        b.setHost("192.168.1.20");
        List<SshConnect> all = List.of(a, b);

        Assert.assertTrue(SshReadOnlyTools.findInList(all, "20") == b, "match by id");
        Assert.assertTrue(SshReadOnlyTools.findInList(all, "生产db服务器") == a, "exact name case-insensitive");
        Assert.assertNull(SshReadOnlyTools.findInList(all, "DB服务器"), "ambiguous partial returns null");
        Assert.assertTrue(SshReadOnlyTools.findInList(all, "测试DB") == b, "unique partial matches");
    }
}
