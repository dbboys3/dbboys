import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.model.Connect;

import java.sql.*;

/** openGauss 远程 JDBC 连通测试（连接信息见 live-test.properties）。 */
public class OpenGaussJdbcTest {
    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect database = LiveTestConfig.savedConnection("opengauss");
        try (Connection conn = new ConnectionServiceImpl().createConnection(new Connect(database))) {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("select version(), current_database(), current_user")) {
                while (rs.next()) {
                    System.out.println("VERSION: " + rs.getString(1));
                    System.out.println("DB: " + rs.getString(2) + " USER: " + rs.getString(3));
                }
            }
            try (Statement st = conn.createStatement()) {
                st.execute("drop schema if exists dbboys_it cascade");
                st.execute("create schema dbboys_it");
                st.execute("create table dbboys_it.t(id int primary key, name varchar(50))");
                st.execute("insert into dbboys_it.t values (1, '张三'), (2, '李四')");
                try (ResultSet rs = st.executeQuery("select count(*), max(name) from dbboys_it.t")) {
                    rs.next();
                    System.out.println("CRUD ok: count=" + rs.getInt(1) + " max=" + rs.getString(2));
                }
                st.execute("drop schema dbboys_it cascade");
                System.out.println("CLEANUP ok");
            }
        }
        System.out.println("JDBC TEST PASSED");
    }
}
