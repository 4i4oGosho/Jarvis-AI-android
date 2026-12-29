cd /data/data/bg.gerdjika.jarvis/shared_prefs || exit 1
sed -e 's#<boolean name="offKnown" value="[a-z]*" />##' -e 's#<boolean name="off" value="[a-z]*" />##' -e 's#<boolean name="listening" value="[a-z]*" />##' -e 's#</map>#<boolean name="listening" value="false" /></map>#' jarvis.xml > /data/local/tmp/j.xml
cat /data/local/tmp/j.xml > jarvis.xml; grep -E '"off|"listening' jarvis.xml
