package com.hkmc.cluster;
public class NavigationCluster {
    public void updateLaneInfo(byte[] laneInfo) {}
    public void updateRemainDis(int remained_distance, int scale_unit, int under_decimal, int nv_display_TG) {}
    public void updateTBTInfo(int displayType, int sideStreet, float direction, float distance, int distanceErr, int combiSideStreet, int scale, int barGraphLevel, int barGraphLevelErr) {}
    public void updateTBTSubInfo2C(int d1, int t1, int u1, int d2, int t2, int u2, int d3, int t3, int u3) {}
    public void updateTBTTrapInfoNew(NaviTbtTrapInfo info) {}

    public static class NaviTbtTrapInfo {
        public int fixedSpeed, mobileSpeed, overSpeedAlarm, redlineSpeed, nonSpeed, warningZone, curveWarning,
                mergeWarning, tollGateCurrency, tollGate, displayTG, barGraphLevel, speedLimit, busSpeed,
                speedLimitType, speedLimitUnit, speedInfoType, warningZone2, warningZone3, warningZone4,
                displayCountry, cameraSafetyAlert;
        public NaviTbtTrapInfo() {}
    }
}
