package cn.myscore.app;

import android.graphics.Path;

/** Functional icons on one 24-unit grid, drawn with Ui.Icon's rounded 1.75-unit stroke. */
final class AppIcons {
    private AppIcons() {}

    static Path path(String kind) {
        Path p=new Path();
        switch(kind) {
            case "subscriptions" -> {
                p.moveTo(7.5f,3.5f);p.lineTo(16.5f,3.5f);p.quadTo(18.5f,3.5f,18.5f,5.5f);
                p.lineTo(18.5f,20.5f);p.lineTo(12f,16.8f);p.lineTo(5.5f,20.5f);p.lineTo(5.5f,5.5f);p.quadTo(5.5f,3.5f,7.5f,3.5f);p.close();
                p.moveTo(9.3f,9.8f);p.lineTo(11.2f,11.7f);p.lineTo(14.8f,8.1f);
            }
            case "app-update" -> {
                p.addCircle(12f,12f,8.5f,Path.Direction.CW);
                p.moveTo(12f,16.2f);p.lineTo(12f,8.0f);p.moveTo(8.8f,11.2f);p.lineTo(12f,8.0f);p.lineTo(15.2f,11.2f);
            }
            case "sources" -> {
                p.addRoundRect(4f,4.5f,20f,10.5f,2.2f,2.2f,Path.Direction.CW);
                p.addRoundRect(4f,13.5f,20f,19.5f,2.2f,2.2f,Path.Direction.CW);
                p.addCircle(7.5f,7.5f,0.8f,Path.Direction.CW);
                p.addCircle(7.5f,16.5f,0.8f,Path.Direction.CW);
                p.moveTo(11.5f,7.5f);p.lineTo(16.5f,7.5f);
                p.moveTo(11.5f,16.5f);p.lineTo(16.5f,16.5f);
            }
            case "help" -> {
                p.addCircle(12f,12f,8.5f,Path.Direction.CW);
                p.moveTo(9.6f,9.2f);p.cubicTo(9.6f,6.2f,14.6f,6.2f,14.6f,9.2f);p.cubicTo(14.6f,11.0f,12.0f,11.4f,12.0f,13.4f);
                p.addCircle(12f,16.7f,0.55f,Path.Direction.CW);
            }
            case "matches", "trophy" -> {
                p.moveTo(6.5f,3.5f);p.lineTo(17.5f,3.5f);p.lineTo(17.5f,8.5f);
                p.cubicTo(17.5f,12.2f,15.0f,14.5f,12.0f,14.5f);
                p.cubicTo(9.0f,14.5f,6.5f,12.2f,6.5f,8.5f);p.close();
                p.moveTo(6.5f,5.5f);p.cubicTo(3.5f,5.5f,3.5f,10.2f,7.0f,10.8f);
                p.moveTo(17.5f,5.5f);p.cubicTo(20.5f,5.5f,20.5f,10.2f,17.0f,10.8f);
                p.moveTo(12f,14.5f);p.lineTo(12f,19.5f);p.moveTo(8.5f,19.5f);p.lineTo(15.5f,19.5f);
            }
            case "standings" -> {
                p.moveTo(3.5f,19.5f);p.lineTo(3.5f,12f);p.lineTo(9f,12f);
                p.moveTo(9f,19.5f);p.lineTo(9f,5f);p.lineTo(15f,5f);p.lineTo(15f,19.5f);
                p.moveTo(15f,9f);p.lineTo(20.5f,9f);p.lineTo(20.5f,19.5f);
                p.moveTo(3.5f,19.5f);p.lineTo(20.5f,19.5f);
            }
            case "preferences" -> {
                p.moveTo(4f,8.5f);p.lineTo(7.8f,8.5f);p.addCircle(10.2f,8.5f,2.3f,Path.Direction.CW);p.moveTo(12.6f,8.5f);p.lineTo(20f,8.5f);
                p.moveTo(4f,15.5f);p.lineTo(11.4f,15.5f);p.addCircle(13.8f,15.5f,2.3f,Path.Direction.CW);p.moveTo(16.2f,15.5f);p.lineTo(20f,15.5f);
            }
            case "chevron-down" -> {
                p.moveTo(7f,9.5f);p.lineTo(12f,14.5f);p.lineTo(17f,9.5f);
            }
            case "chevron-up" -> {
                p.moveTo(7f,14.5f);p.lineTo(12f,9.5f);p.lineTo(17f,14.5f);
            }
            case "reorder" -> {
                p.moveTo(4f,7f);p.lineTo(13f,7f);
                p.moveTo(4f,12f);p.lineTo(11f,12f);
                p.moveTo(4f,17f);p.lineTo(13f,17f);
                p.moveTo(17.5f,6.5f);p.lineTo(17.5f,17.5f);
                p.moveTo(15f,9f);p.lineTo(17.5f,6.5f);p.lineTo(20f,9f);
                p.moveTo(15f,15f);p.lineTo(17.5f,17.5f);p.lineTo(20f,15f);
            }
            case "drag-handle" -> {
                p.moveTo(5.5f,9.5f);p.lineTo(18.5f,9.5f);
                p.moveTo(5.5f,14.5f);p.lineTo(18.5f,14.5f);
            }
            case "layers" -> {
                p.moveTo(12f,4f);p.lineTo(20f,8.5f);p.lineTo(12f,13f);p.lineTo(4f,8.5f);p.close();
                p.moveTo(4f,12.5f);p.lineTo(12f,17f);p.lineTo(20f,12.5f);
                p.moveTo(4f,16.5f);p.lineTo(12f,21f);p.lineTo(20f,16.5f);
            }
            case "bell" -> {
                p.moveTo(6.5f,16f);p.lineTo(17.5f,16f);
                p.moveTo(18f,16f);p.lineTo(16.5f,13.5f);p.lineTo(16.5f,10f);
                p.cubicTo(16.5f,6.8f,14.5f,4.5f,12f,4.5f);
                p.cubicTo(9.5f,4.5f,7.5f,6.8f,7.5f,10f);
                p.lineTo(7.5f,13.5f);p.lineTo(6f,16f);
                p.moveTo(10f,18.5f);p.quadTo(12f,20.5f,14f,18.5f);
            }
            case "bell-check" -> {
                p.moveTo(6.5f,16f);p.lineTo(17.5f,16f);
                p.moveTo(18f,16f);p.lineTo(16.5f,13.5f);p.lineTo(16.5f,10f);
                p.cubicTo(16.5f,6.8f,14.5f,4.5f,12f,4.5f);
                p.cubicTo(9.5f,4.5f,7.5f,6.8f,7.5f,10f);
                p.lineTo(7.5f,13.5f);p.lineTo(6f,16f);
                p.moveTo(10f,18.5f);p.quadTo(12f,20.5f,14f,18.5f);
                p.moveTo(9.4f,11.6f);p.lineTo(11.3f,13.5f);p.lineTo(14.8f,9.6f);
            }
            case "bracket" -> {
                p.moveTo(4f,6f);p.lineTo(9f,6f);p.lineTo(9f,12f);p.lineTo(4f,12f);
                p.moveTo(9f,9f);p.lineTo(14.5f,9f);p.lineTo(14.5f,15.5f);p.lineTo(20f,15.5f);
                p.moveTo(4f,18f);p.lineTo(14.5f,18f);p.lineTo(14.5f,15.5f);
            }
            case "share" -> {
                p.addCircle(17.5f,5.5f,2.3f,Path.Direction.CW);
                p.addCircle(6.5f,12f,2.3f,Path.Direction.CW);
                p.addCircle(17.5f,18.5f,2.3f,Path.Direction.CW);
                p.moveTo(8.5f,10.8f);p.lineTo(15.5f,6.7f);
                p.moveTo(8.5f,13.2f);p.lineTo(15.5f,17.3f);
            }
            case "heart" -> {
                p.moveTo(12f,19.6f);
                p.cubicTo(6f,15.6f,3.5f,12.2f,3.5f,8.8f);
                p.cubicTo(3.5f,6.2f,5.5f,4.5f,8f,4.5f);
                p.cubicTo(9.8f,4.5f,11.2f,5.5f,12f,6.9f);
                p.cubicTo(12.8f,5.5f,14.2f,4.5f,16f,4.5f);
                p.cubicTo(18.5f,4.5f,20.5f,6.2f,20.5f,8.8f);
                p.cubicTo(20.5f,12.2f,18f,15.6f,12f,19.6f);
                p.close();
            }
            case "activity" -> {
                p.moveTo(3f,12f);p.lineTo(7f,12f);p.lineTo(9.5f,5.5f);
                p.lineTo(14.5f,18.5f);p.lineTo(17f,12f);p.lineTo(21f,12f);
            }
            default -> {return null;}
        }
        return p;
    }

    static Path accentPath(String kind) {
        if ("bell-check".equals(kind)) {
            Path p = new Path();
            p.moveTo(9.4f, 11.6f); p.lineTo(11.3f, 13.5f); p.lineTo(14.8f, 9.6f);
            return p;
        }
        if ("subscriptions".equals(kind)) {
            Path p = new Path();
            p.moveTo(9.3f, 9.8f); p.lineTo(11.2f, 11.7f); p.lineTo(14.8f, 8.1f);
            return p;
        }
        return null;
    }

    static Path basePath(String kind) {
        if ("bell-check".equals(kind)) return path("bell");
        if ("subscriptions".equals(kind)) {
            Path p = new Path();
            p.moveTo(7.5f, 3.5f); p.lineTo(16.5f, 3.5f); p.quadTo(18.5f, 3.5f, 18.5f, 5.5f);
            p.lineTo(18.5f, 20.5f); p.lineTo(12f, 16.8f); p.lineTo(5.5f, 20.5f); p.lineTo(5.5f, 5.5f); p.quadTo(5.5f, 3.5f, 7.5f, 3.5f); p.close();
            return p;
        }
        return path(kind);
    }
}
