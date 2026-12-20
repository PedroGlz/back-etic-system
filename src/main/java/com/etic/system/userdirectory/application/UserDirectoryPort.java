package com.etic.system.userdirectory.application;
import java.util.List;import java.util.Map;
public interface UserDirectoryPort {
    UserPage findAssignable(String search,int page,int size);
    Map<String,UserProfile> findProfiles(List<String> userIds);
    Map<String,HistoricalResolution> resolveHistorical(List<String> identifiers);
    record UserSummary(String idUser,String fullName,String username) {}
    record UserProfile(String idUser,String fullName,String username,boolean active,String status,boolean assignable) {}
    record HistoricalResolution(String identifier,String status,String idUser) {}
    record UserPage(List<UserSummary> items,int page,int size,long total,int totalPages) {}
}
